package com.shibo.coach.history;

import com.shibo.coach.auth.TestMailbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.ai.AiClient;
import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class HistoryFlowTest {

    private static final String HISTORY = "/api/v1/history";
    private static final Instant SETTLED = Instant.parse("2026-12-20T10:20:30.123456Z");

    @Autowired MockMvc mvc;
    @Autowired TestMailbox mailbox;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @MockitoBean AiClient ai;
    private User owner;

    @BeforeEach
    void registerOwner() throws Exception {
        owner = register();
    }

    @Test
    void keysetUsesSettlementTimeAndDatabaseUuidOrderWithoutGaps() throws Exception {
        UUID high = UUID.fromString("ffffffff-ffff-4fff-8fff-ffffffffffff");
        UUID middle = UUID.fromString("80000000-0000-4000-8000-000000000000");
        UUID low = UUID.fromString("00000000-0000-4000-8000-000000000001");
        UUID older = UUID.randomUUID();
        UUID newest = UUID.randomUUID();
        add(owner.id(), low, "SETTLED", "DEGRADED", null, 50d, 1, SETTLED);
        add(owner.id(), high, "SETTLED", "DEGRADED", null, 50d, 1, SETTLED);
        add(owner.id(), older, "SETTLED", "DEGRADED", null, 50d, 1, SETTLED.minusNanos(1000));
        add(owner.id(), middle, "SETTLED", "DEGRADED", null, 50d, 1, SETTLED);

        var first = page("?limit=2");
        assertIds(first, high, middle);
        assertThat(first.get("hasMore").asBoolean()).isTrue();
        // 插在第一页之前的新结算不会把之前已返回的行挤进下一页。
        add(owner.id(), newest, "SETTLED", "DEGRADED", null, 50d, 1, SETTLED.plusNanos(1000));
        var last = page("?limit=2&cursor=" + first.get("nextCursor").asText());
        assertIds(last, low, older);
        assertThat(last.get("hasMore").asBoolean()).isFalse();
        assertThat(last.get("nextCursor").isNull()).isTrue();
        assertIds(page("?cursor="), newest, high, middle, low, older);
    }

    @Test
    void authorizationAndStatusFiltersCannotLeakAnotherUsersRecords() throws Exception {
        var other = register();
        UUID own = UUID.randomUUID();
        UUID foreign = UUID.randomUUID();
        add(owner.id(), own, "SETTLED", "SCORED", 10d, 25d, 1, SETTLED);
        add(other.id(), foreign, "SETTLED", "DEGRADED", null, 50d, 1, SETTLED.plusSeconds(3));
        add(owner.id(), UUID.randomUUID(), "IN_PROGRESS", null, null, null, 1, null);
        add(owner.id(), UUID.randomUUID(), "ABANDONED", null, null, null, 1, SETTLED.plusSeconds(5));
        mvc.perform(get(HISTORY).cookie(new Cookie("guest_token", "guest")))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(HISTORY).param("limit", "x")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/sessions/" + foreign + "/report").cookie(owner.cookie()))
                .andExpect(status().isNotFound());
        assertIds(page(""), own);
        assertIds(body(mvc.perform(get(HISTORY).cookie(other.cookie())).andExpect(status().isOk()).andReturn()),
                foreign);
    }

    @Test
    void paginationValidatesInputsAndUsesDefaultAndMaximumSizes() throws Exception {
        for (String limit : new String[]{"0", "51", "xyz", "2147483648"}) {
            mvc.perform(get(HISTORY).cookie(owner.cookie()).param("limit", limit))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(get(HISTORY).cookie(owner.cookie()).param("cursor", "%!bad"))
                .andExpect(status().isBadRequest());
        assertIds(page("?limit=1"));
        for (int i = 0; i < 51; i++) {
            add(owner.id(), UUID.randomUUID(), "SETTLED", "DEGRADED", null, 50d, 1, SETTLED.plusSeconds(i));
        }
        assertThat(page("").get("items")).hasSize(10);
        var largest = page("?limit=50");
        assertThat(largest.get("items")).hasSize(50);
        assertThat(page("?limit=50&cursor=" + largest.get("nextCursor").asText()).get("items")).hasSize(1);
    }

    @Test
    void persistedScoresIncludeCorrectDenominatorsAndReadOnlySnapshotReport() throws Exception {
        UUID complete = UUID.randomUUID();
        UUID partial = UUID.randomUUID();
        UUID degraded = UUID.randomUUID();
        add(owner.id(), complete, "SETTLED", "SCORED", 65d, 100d, 1, SETTLED.plusSeconds(2));
        add(owner.id(), partial, "SETTLED", "PARTIAL", 37d, 100d, 2, SETTLED.plusSeconds(1));
        add(owner.id(), degraded, "SETTLED", "DEGRADED", null, 100d, 1, SETTLED);
        addQuestion(complete, 0, "SCORED", 65d, 100);
        UUID original = addQuestion(partial, 0, "SCORED", 37d, 40);
        addQuestion(partial, 1, "DEGRADED", null, 60);
        addQuestion(degraded, 0, "DEGRADED", null, 100);

        var quotaBefore = body(mvc.perform(get("/api/v1/config").cookie(owner.cookie()))
                .andExpect(status().isOk()).andReturn()).get("remainingSessionsToday");
        String budget = "SELECT COALESCE(SUM(used_micros), 0) + COALESCE(SUM(reserved_micros), 0) FROM ai_cost_usage";
        Long budgetBefore = db.queryForObject(budget, Long.class);
        String reportUrl = "/api/v1/sessions/" + partial + "/report";
        var reportBefore = body(mvc.perform(get(reportUrl).cookie(owner.cookie()))
                .andExpect(status().isOk()).andReturn());

        assertThat(db.update("""
                UPDATE questions SET title='new title', prompt='new prompt', reference_answer='new answer',
                    oral_summary='new summary', content_hash='new hash' WHERE id=?
                """, original)).isOne();
        var reportAfter = body(mvc.perform(get(reportUrl).cookie(owner.cookie()))
                .andExpect(status().isOk()).andReturn());
        assertThat(reportAfter).isEqualTo(reportBefore);
        assertThat(reportAfter.at("/questions/0/originalQuestion/prompt").asText()).isEqualTo("old prompt");
        assertThat(reportAfter.at("/questions/0/result/referenceAnswer").asText()).isEqualTo("old answer");
        assertThat(reportAfter.at("/questions/0/result/score/0/score").asDouble()).isEqualTo(37d);

        var items = page("").get("items");
        assertScore(items.get(0), "SCORED", 65d, 100d);
        assertScore(items.get(1), "PARTIAL", 37d, 40d);
        assertScore(items.get(2), "DEGRADED", null, 0d);
        assertThat(items.get(1).get("questionCount").asInt()).isEqualTo(2);
        assertThat(items.get(1).get("category").asText()).isEqualTo("Java基础");
        assertThat(items.get(1).get("settledAt").asText()).isEqualTo(SETTLED.plusSeconds(1).toString());
        assertThat(body(mvc.perform(get("/api/v1/config").cookie(owner.cookie()))
                .andExpect(status().isOk()).andReturn()).get("remainingSessionsToday")).isEqualTo(quotaBefore);
        assertThat(db.queryForObject(budget, Long.class)).isEqualTo(budgetBefore);
        verify(ai, never()).evaluate(any(), any());
    }

    private JsonNode page(String query) throws Exception {
        return body(mvc.perform(get(HISTORY + query).cookie(owner.cookie()))
                .andExpect(status().isOk()).andReturn());
    }

    private void assertIds(JsonNode page, UUID... ids) {
        assertThat(StreamSupport.stream(page.get("items").spliterator(), false)
                .map(row -> UUID.fromString(row.get("sessionId").asText())).toList()).containsExactly(ids);
    }

    private void assertScore(JsonNode row, String status, Double total, double denominator) {
        assertThat(row.get("scoreStatus").asText()).isEqualTo(status);
        if (total == null) {
            assertThat(row.get("totalScore").isNull()).isTrue();
        } else {
            assertThat(row.get("totalScore").asDouble()).isEqualTo(total);
        }
        assertThat(row.get("scoredMaxScore").asDouble()).isEqualTo(denominator);
        assertThat(row.get("maxScore").asDouble()).isEqualTo(100d);
    }

    private User register() throws Exception {
        var result = mvc.perform(post("/api/v1/auth/register").contentType("application/json")
                        .content(mailbox.registration(mvc, UUID.randomUUID() + "@example.test", "History-test-2026!")))
                .andExpect(status().isCreated()).andReturn();
        return new User(UUID.fromString(body(result).get("id").asText()),
                result.getResponse().getCookie("coach_session"));
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private void add(UUID user, UUID id, String status, String scoreStatus,
                     Double total, Double max, int count, Instant settled) {
        db.update("""
                INSERT INTO practice_sessions (id, user_id, status, category, total_score, max_score,
                    score_status, question_count, settled_at)
                VALUES (?, ?, ?, 'Java基础', ?, ?, ?, ?, ?)
                """, id, user, status, total, max, scoreStatus, count,
                settled == null ? null : Timestamp.from(settled));
    }

    private UUID addQuestion(UUID session, int sort, String status, Double total, int max) {
        UUID question = UUID.randomUUID();
        db.update("""
                INSERT INTO questions (id, code, category, title, prompt, reference_answer, oral_summary,
                    visibility, content_hash)
                VALUES (?, ?, 'Java基础', 'old title', 'old prompt', 'old answer', 'old summary', 'public', 'hash')
                """, question, question.toString());
        String snapshot = """
                {"code":"test","category":"Java基础","title":"old title","prompt":"old prompt",
                 "referenceAnswer":"old answer","oralSummary":"old summary","maxScore":%d}
                """.formatted(max);
        String score = total == null ? null : "[{\"code\":\"test\",\"score\":" + total + "}]";
        db.update("""
                INSERT INTO session_questions (id, session_id, question_id, sort_order, question_snapshot,
                    status, score_status, score_json, total_score, max_score)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), session, question, sort, snapshot, status, status, score, total, max);
        return question;
    }

    private record User(UUID id, Cookie cookie) {
    }
}
