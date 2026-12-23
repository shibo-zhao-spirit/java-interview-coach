package com.shibo.coach.session;

import com.shibo.coach.auth.TestMailbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.ai.AiClient;
import com.shibo.coach.ai.AiException;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"app.guest-questions-per-session=1", "app.user-questions-per-session=1",
        "app.user-sessions-per-day=20", "app.burst.login-limit=1000", "app.burst.answer-limit=1000"})
@AutoConfigureMockMvc
class MistakeBookFlowTest {
    @Autowired MockMvc mvc;
    @Autowired TestMailbox mailbox;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired AnswerService answers;
    @MockitoBean AiClient ai;

    @Test
    void initialScoreBelowSixtyAddsButExactlySixtyAndAboveNeverCreate() throws Exception {
        var user = register();
        UUID low = seed();
        var first = score(user, low, 2, 3);
        assertThat(item(user, low)).singleElement().satisfies(row -> {
            assertThat(row.latest()).isEqualTo(59);
            assertThat(row.best()).isEqualTo(59);
            assertThat(row.session()).isEqualTo(first.session());
        });
        UUID boundary = seed();
        var exact = score(user, boundary, 3, 3);
        assertThat(exact.total()).isEqualTo(60);
        assertThat(item(user, boundary)).isEmpty();
        UUID high = seed();
        var higher = score(user, high, 4, 4);
        assertThat(higher.total()).isEqualTo(80);
        assertThat(item(user, high)).isEmpty();
    }

    @Test
    void repeatsPreserveAddedAtAndBestAndOnlyALaterLowScoreReaddsAfterRemoval() throws Exception {
        var user = register();
        UUID question = seed();
        score(user, question, 2, 3);
        var first = item(user, question).getFirst();
        // 保存首入时间，同时让更新时间的验收不依赖时钟分辨率。
        Instant olderUpdate = Instant.parse("2020-01-01T00:00:00Z");
        db.update("UPDATE mistake_book_items SET updated_at=? WHERE id=?", Timestamp.from(olderUpdate), first.id());
        var lowAgain = score(user, question, 1, 2);
        var second = item(user, question).getFirst();
        assertThat(second.id()).isEqualTo(first.id());
        assertThat(second.addedAt()).isEqualTo(first.addedAt());
        assertThat(second.updatedAt()).isAfter(olderUpdate);
        assertThat(second.latest()).isEqualTo(39);
        assertThat(second.best()).isEqualTo(59);
        assertThat(second.session()).isEqualTo(lowAgain.session());
        var improved = score(user, question, 4, 4);
        var third = item(user, question).getFirst();
        assertThat(third.id()).isEqualTo(first.id());
        assertThat(third.addedAt()).isEqualTo(first.addedAt());
        assertThat(third.updatedAt()).isAfterOrEqualTo(second.updatedAt());
        assertThat(third.latest()).isEqualTo(80);
        assertThat(third.best()).isEqualTo(80);
        assertThat(third.session()).isEqualTo(improved.session());

        String report = "/api/v1/sessions/" + third.session() + "/report";
        var reportBefore = mvc.perform(get(report).cookie(user.cookie())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(mistakes(user, "").at("/items/0/reportAvailable").asBoolean()).isTrue();
        for (int i = 0; i < 2; i++) {
            mvc.perform(delete("/api/v1/mistakes/" + question).cookie(user.cookie()))
                    .andExpect(status().isNoContent());
        }
        assertMistakeIds(mistakes(user, ""));
        var reportAfter = mvc.perform(get(report).cookie(user.cookie())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(reportAfter).isEqualTo(reportBefore);
        score(user, question, 3, 3);
        assertThat(item(user, question)).isEmpty();
        var reentry = score(user, question, 1, 2);
        assertThat(item(user, question)).singleElement().satisfies(row -> {
            assertThat(row.id()).isNotEqualTo(first.id());
            assertThat(row.best()).isEqualTo(39);
            assertThat(row.latest()).isEqualTo(39);
            assertThat(row.session()).isEqualTo(reentry.session());
        });
    }

    @Test
    void guestsAndDegradedScoresNeverAdd() throws Exception {
        UUID guestQuestion = seed();
        var guest = open(null, guestQuestion);
        when(ai.evaluate(any(), any())).thenReturn(result(2, 3, null));
        assertThat(submit(guest, "guest-score", null)).contains("event: score", "\"totalScore\":59.0");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM mistake_book_items WHERE question_id=?",
                Integer.class, guestQuestion)).isZero();

        var user = register();
        UUID unavailable = seed();
        var round = open(user, unavailable);
        doThrow(new AiException("fixture failure")).when(ai).evaluate(any(), any());
        assertThat(submit(round, "degraded-score", null)).contains("event: degraded", "参考答案")
                .doesNotContain("event: score");
        assertThat(item(user, unavailable)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void hintPathAlwaysEntersMistakesAndCapsEvenPerfectRecovery(boolean recovered) throws Exception {
        var user = register();
        UUID question = seed();
        db.update("UPDATE questions SET prompt='final 的作用是什么？' WHERE id=?", question);
        var round = open(user, question);
        var missed = new AiClient.AiResult(List.of(new AiClient.CriterionScore("light", 0, "", true),
                new AiClient.CriterionScore("heavy", 0, "", true)), 100, 10, 5, true, null);
        when(ai.evaluate(any(), any())).thenReturn(missed, recovered ? result(5, 5, null) : missed);
        assertThat(submit(round, "initial", null)).contains("event: followup", "提示", "被修饰的对象")
                .doesNotContain("细节", "重点", "参考答案");
        assertThat(item(user, question)).isEmpty();
        var followup = json.readTree(mvc.perform(get(round.route()).cookie(round.cookie())).andReturn()
                .getResponse().getContentAsByteArray()).at("/currentQuestion/activeInteractionId").asText();
        var outcome = recovered ? "HINT_ANSWERED" : "HINT_MISSED";
        assertThat(submit(round, "final", followup)).contains("event: score", outcome).doesNotContain("event: followup");
        assertThat(submit(round, "final", followup)).contains(outcome);
        assertThat(item(user, question)).singleElement().satisfies(row ->
                assertThat(row.latest()).isEqualTo(recovered ? 60 : 0));
        mvc.perform(post(round.answerRoute().replace("/answers", "/next")).cookie(round.cookie()))
                .andExpect(status().isOk());
        var report = json.readTree(mvc.perform(get(round.route() + "/report").cookie(round.cookie()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        assertThat(report.at("/questions/0/result/outcome").asText()).isEqualTo(outcome);
        assertThat(report.path("totalScore").asDouble()).isEqualTo(recovered ? 60 : 0);
        verify(ai, times(2)).evaluate(any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void evenNinetyFivePercentEntersOnlyForAConceptError(boolean wrong) throws Exception {
        var user = register();
        UUID id = seed();
        var round = open(user, id);
        var initial = new AiClient.AiResult(List.of(
                new AiClient.CriterionScore("light", 0, wrong ? "证据" : "", true, wrong ? 0 : null, false, wrong),
                new AiClient.CriterionScore("heavy", 5, "证据", false, 0)), 0, 10, 5, false,
                "light", AiClient.QuestionKind.BASIC, null, null);
        when(ai.evaluate(any(), any())).thenReturn(initial, result(5, 5, null));
        assertThat(submit(round, "first", null)).contains("event: followup");
        var followup = json.readTree(mvc.perform(get(round.route()).cookie(round.cookie())).andReturn()
                .getResponse().getContentAsByteArray()).at("/currentQuestion/activeInteractionId").asText();
        assertThat(submit(round, "second", followup)).contains("event: score", "\"totalScore\":99.0");
        if (wrong) assertThat(item(user, id)).singleElement().satisfies(row -> assertThat(row.latest()).isEqualTo(99));
        else assertThat(item(user, id)).isEmpty();
    }

    @Test
    void lowInitialScoreStaysInMistakesAfterSuccessfulCorrection() throws Exception {
        var user = register();
        UUID id = seed();
        var round = open(user, id);
        when(ai.evaluate(any(), any())).thenReturn(result(5, 1, "heavy"), result(5, 5, null));
        assertThat(submit(round, "first", null)).contains("event: followup");
        var followup = json.readTree(mvc.perform(get(round.route()).cookie(round.cookie())).andReturn()
                .getResponse().getContentAsByteArray()).at("/currentQuestion/activeInteractionId").asText();
        assertThat(submit(round, "second", followup)).contains("event: score", "\"totalScore\":81.0");
        assertThat(item(user, id)).singleElement().satisfies(row -> assertThat(row.latest()).isEqualTo(81));
    }

    @Test
    void provisionalFollowupAndReplaysDoNotWriteUntilFinalScore() throws Exception {
        var user = register();
        UUID question = seed();
        var round = open(user, question);
        when(ai.evaluate(any(), any())).thenReturn(result(2, 3, "light"), result(1, 3, null));
        assertThat(submit(round, "initial", null)).contains("event: followup").doesNotContain("event: score");
        assertThat(item(user, question)).isEmpty();
        assertThat(submit(round, "initial", null)).contains("event: followup");
        assertThat(item(user, question)).isEmpty();
        var followup = json.readTree(mvc.perform(get(round.route()).cookie(round.cookie())).andReturn()
                .getResponse().getContentAsByteArray()).at("/currentQuestion/activeInteractionId").asText();
        String finalEvents = submit(round, "final", followup);
        assertThat(finalEvents).contains("event: score", "\"totalScore\":58.0");
        var saved = item(user, question).getFirst();
        assertThat(saved.latest()).isEqualTo(58);
        assertThat(submit(round, "final", followup)).contains("event: score");
        assertThat(item(user, question)).containsExactly(saved);
        verify(ai, times(2)).evaluate(any(), any());
    }

    @Test
    void sameAnswerConcurrentReplayLeavesOneMistakeRecord() throws Exception {
        var user = register();
        UUID question = seed();
        var round = open(user, question);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return result(2, 3, null);
        }).when(ai).evaluate(any(), any());
        MvcResult request = pending(round, "same", null);
        try {
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(submit(round, "same", null)).contains("PROCESSING").doesNotContain("event: score");
            assertThat(item(user, question)).isEmpty();
        } finally {
            release.countDown();
        }
        assertThat(events(request)).contains("event: score");
        var entry = item(user, question).getFirst();
        assertThat(submit(round, "same", null)).contains("event: score");
        assertThat(item(user, question)).containsExactly(entry);
        verify(ai).evaluate(any(), any());
    }

    @Test
    void timeoutWinnerCannotBeOverwrittenByLateLowScore() throws Exception {
        var user = register();
        UUID question = seed();
        var round = open(user, question);
        doAnswer(call -> {
            db.update("UPDATE session_questions SET processing_started_at=? WHERE id=?",
                    Timestamp.from(Instant.now().minusSeconds(3600)), round.sessionQuestion());
            answers.expireStalledAnswers();
            return result(2, 3, null);
        }).when(ai).evaluate(any(), any());
        assertThat(submit(round, "late", null)).contains("event: degraded", "AI_TIMEOUT")
                .doesNotContain("event: score");
        assertThat(item(user, question)).isEmpty();
        assertThat(submit(round, "late", null)).contains("event: degraded", "AI_TIMEOUT");
        assertThat(item(user, question)).isEmpty();
    }

    @Test
    void failedMistakeWriteRollsBackFinalScoreAndOnlySendsDegraded() throws Exception {
        var user = register();
        UUID question = seed();
        var round = open(user, question);
        String constraint = "ck_fixture_mistake_" + question.toString().replace("-", "").substring(0, 12);
        db.execute("ALTER TABLE mistake_book_items ADD CONSTRAINT " + constraint
                + " CHECK (question_id <> CAST('" + question + "' AS UUID) OR latest_score >= 60)");
        try {
            when(ai.evaluate(any(), any())).thenReturn(result(2, 3, null));
            assertThat(submit(round, "rejected-write", null)).contains("event: degraded", "PROCESSING_ERROR")
                    .doesNotContain("event: score");
            assertThat(item(user, question)).isEmpty();
            assertThat(db.queryForObject("SELECT status FROM session_questions WHERE id=?",
                    String.class, round.sessionQuestion())).isEqualTo("DEGRADED");
            assertThat(db.queryForObject("SELECT total_score FROM session_questions WHERE id=?",
                    Double.class, round.sessionQuestion())).isNull();
            assertThat(db.queryForObject("SELECT score_json FROM session_questions WHERE id=?",
                    String.class, round.sessionQuestion())).isNull();
        } finally {
            db.execute("ALTER TABLE mistake_book_items DROP CONSTRAINT " + constraint);
        }
    }


    @Test
    void listUsesUpdatedAtAndInternalIdAsStableCursor() throws Exception {
        User user = register();
        UUID first = seed();
        UUID second = seed();
        UUID third = seed();
        UUID latest = seed();
        for (UUID question : List.of(first, second, third, latest)) {
            score(user, question, 2, 3);
        }
        Instant same = Instant.parse("2026-12-20T10:20:30.123456Z");
        order(user, first, "ffffffff-ffff-4fff-8fff-ffffffffffff", same);
        order(user, second, "80000000-0000-4000-8000-000000000000", same);
        order(user, third, "00000000-0000-4000-8000-000000000001", same);
        order(user, latest, "00000000-0000-4000-8000-000000000002", same.plusNanos(1000));

        var page = mistakes(user, "?limit=2");
        assertThat(page.get("hasMore").asBoolean()).isTrue();
        assertMistakeIds(page, latest, first);
        assertThat(page.at("/items/1/updatedAt").asText()).isEqualTo(same.toString());
        assertThat(page.at("/items/0").has("id")).isFalse();
        var end = mistakes(user, "?limit=2&cursor=" + page.get("nextCursor").asText());
        assertMistakeIds(end, second, third);
        assertThat(end.get("hasMore").asBoolean()).isFalse();
        assertThat(end.get("nextCursor").isNull()).isTrue();
        assertMistakeIds(mistakes(user, "?cursor="), latest, first, second, third);
        mvc.perform(get("/api/v1/mistakes").cookie(user.cookie()).param("limit", "51"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/mistakes").cookie(user.cookie()).param("cursor", "not!cursor"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void reportAvailabilityAndMaxScoreComeFromOwnedSessionAndStoredScore() throws Exception {
        var user = register();
        UUID question = seed();
        var settled = score(user, question, 2, 3);
        var open = open(user, question);
        when(ai.evaluate(any(), any())).thenReturn(result(4, 4, null));
        assertThat(submit(open, "update-existing", null)).contains("event: score");

        var row = mistakes(user, "").at("/items/0");
        assertThat(row.get("latestSessionId").asText()).isEqualTo(open.session().toString());
        assertThat(row.get("reportAvailable").asBoolean()).isFalse();
        assertThat(row.get("latestScore").asDouble()).isEqualTo(80);
        assertThat(row.get("bestScore").asDouble()).isEqualTo(80);
        assertThat(row.get("maxScore").asDouble()).isEqualTo(100);
        mvc.perform(get(open.route() + "/report").cookie(user.cookie())).andExpect(status().isConflict());

        mvc.perform(post(open.route() + "/abandon").cookie(user.cookie())).andExpect(status().isOk());
        assertThat(mistakes(user, "").at("/items/0/reportAvailable").asBoolean()).isFalse();

        db.update("UPDATE question_criteria SET weight=1 WHERE question_id=?", question);
        assertThat(mistakes(user, "").at("/items/0/maxScore").asDouble()).isEqualTo(100);

        String report = "/api/v1/sessions/" + settled.session() + "/report";
        mvc.perform(get(report).cookie(user.cookie())).andExpect(status().isOk());
        var other = register();
        UUID otherQuestion = seed();
        var foreign = score(other, otherQuestion, 2, 3);
        db.update("UPDATE mistake_book_items SET latest_session_id=? WHERE user_id=? AND question_id=?",
                foreign.session(), user.id(), question);
        assertMissingReport(mistakes(user, "").at("/items/0"));
        db.update("UPDATE mistake_book_items SET latest_session_id=NULL WHERE user_id=? AND question_id=?",
                user.id(), question);
        assertMissingReport(mistakes(user, "").at("/items/0"));
    }

    @Test
    void listsAndDeletesAreOwnerScopedAndDoNotExposePrivateQuestions() throws Exception {
        var first = register();
        var second = register();
        UUID shared = seed();
        score(first, shared, 2, 3);
        score(second, shared, 1, 2);

        UUID privateQuestion = seed();
        db.update("UPDATE questions SET visibility='private',owner_user_id=?,title='private-fixture' WHERE id=?",
                first.id(), privateQuestion);
        score(first, privateQuestion, 2, 3);
        db.update("INSERT INTO mistake_book_items (id, user_id, question_id) VALUES (?, ?, ?)",
                UUID.randomUUID(), second.id(), privateQuestion);
        var firstPage = mistakes(first, "");
        assertThat(firstPage.get("items")).hasSize(2);
        assertThat(firstPage.toString()).contains("private-fixture");
        var secondPage = mistakes(second, "");
        assertMistakeIds(secondPage, shared);
        assertThat(secondPage.toString()).doesNotContain("private-fixture", privateQuestion.toString());
        assertThat(secondPage.at("/items/0/latestScore").asDouble()).isEqualTo(39);

        mvc.perform(get("/api/v1/mistakes")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/v1/mistakes/" + shared)).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/v1/mistakes/" + privateQuestion).cookie(second.cookie()))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/v1/mistakes/" + shared).cookie(first.cookie()))
                .andExpect(status().isNoContent());
        assertMistakeIds(mistakes(first, ""), privateQuestion);
        assertMistakeIds(mistakes(second, ""), shared);
    }

    private void order(User user, UUID question, String id, Instant updatedAt) {
        db.update("UPDATE mistake_book_items SET id=?,updated_at=? WHERE user_id=? AND question_id=?",
                UUID.fromString(id), Timestamp.from(updatedAt), user.id(), question);
    }

    private JsonNode mistakes(User user, String query) throws Exception {
        return json.readTree(mvc.perform(get("/api/v1/mistakes" + query).cookie(user.cookie()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }

    private void assertMistakeIds(JsonNode page, UUID... expected) {
        var actual = StreamSupport.stream(page.get("items").spliterator(), false)
                .map(row -> UUID.fromString(row.get("questionId").asText())).toList();
        assertThat(actual).containsExactly(expected);
    }

    private void assertMissingReport(JsonNode row) {
        assertThat(row.get("latestSessionId").isNull()).isTrue();
        assertThat(row.get("maxScore").isNull()).isTrue();
        assertThat(row.get("reportAvailable").asBoolean()).isFalse();
    }
    private ScoreRun score(User user, UUID question, int light, int heavy) throws Exception {
        var round = open(user, question);
        when(ai.evaluate(any(), any())).thenReturn(result(light, heavy, null));
        double total = light + 19.0 * heavy;
        assertThat(submit(round, "score", null)).contains("event: score", "\"totalScore\":" + total);
        mvc.perform(post(round.answerRoute().replace("/answers", "/next")).cookie(round.cookie()))
                .andExpect(status().isOk());
        return new ScoreRun(round.session(), total);
    }

    private User register() throws Exception {
        UUID fixture = UUID.randomUUID();
        var response = mvc.perform(post("/api/v1/auth/register").with(r -> {
            r.setRemoteAddr(fixture.toString()); return r;
        }).contentType(MediaType.APPLICATION_JSON)
                .content(mailbox.registration(mvc, fixture + "@example.test", "fixture-pw-123")))
                .andExpect(status().isCreated()).andReturn().getResponse();
        UUID id = UUID.fromString(json.readTree(response.getContentAsByteArray()).get("id").asText());
        return new User(id, response.getCookie("coach_session"));
    }

    private Round open(User user, UUID question) throws Exception {
        var builder = post("/api/v1/sessions").header("Idempotency-Key", UUID.randomUUID())
                .with(r -> {r.setRemoteAddr(question.toString()); return r;})
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("category", question)));
        if (user != null) builder.cookie(user.cookie());
        var response = mvc.perform(builder).andExpect(status().isCreated()).andReturn().getResponse();
        var session = json.readTree(response.getContentAsByteArray());
        return new Round(UUID.fromString(session.get("id").asText()),
                UUID.fromString(session.at("/currentQuestion/id").asText()),
                user == null ? response.getCookie("guest_token") : user.cookie());
    }

    private UUID seed() {
        UUID q = UUID.randomUUID();
        db.update("""
                INSERT INTO questions(id,code,category,title,prompt,reference_answer,oral_summary,visibility,content_hash)
                VALUES (?, ?, ?, '示例', '问题', '参考答案', '口述', 'public', 'fixture')
                """, q, q.toString(), q.toString());
        db.update("""
                INSERT INTO question_criteria(id,question_id,code,description,weight,ambiguity_hint,sort_order)
                VALUES (?, ?, 'light', '细节', 5, '不完整', 0), (?, ?, 'heavy', '重点', 95, '不完整', 1)
                """, UUID.randomUUID(), q, UUID.randomUUID(), q);
        return q;
    }

    private AiClient.AiResult result(int light, int heavy, String followup) {
        return new AiClient.AiResult(List.of(new AiClient.CriterionScore("light", light, "证据", false),
                new AiClient.CriterionScore("heavy", heavy, "证据", false)), 100, 10, 5, true, followup);
    }

    private MvcResult pending(Round round, String key, String followup) throws Exception {
        var payload = followup == null ? Map.of("answerText", "初次证据")
                : Map.of("answerText", "补充证据", "followupId", followup);
        return mvc.perform(post(round.answerRoute()).cookie(round.cookie()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload)))
                .andExpect(status().isOk()).andExpect(request().asyncStarted()).andReturn();
    }

    private String submit(Round round, String key, String followup) throws Exception {
        return events(pending(round, key, followup));
    }

    private String events(MvcResult pending) throws Exception {
        return mvc.perform(asyncDispatch(pending)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private List<Item> item(User user, UUID question) {
        return db.query("""
                SELECT id, latest_score, best_score, latest_session_id, added_at, updated_at
                FROM mistake_book_items WHERE user_id=? AND question_id=?
                """, (rs, row) -> new Item(rs.getObject("id", UUID.class), rs.getDouble("latest_score"),
                rs.getDouble("best_score"), rs.getObject("latest_session_id", UUID.class),
                rs.getTimestamp("added_at").toInstant(), rs.getTimestamp("updated_at").toInstant()),
                user.id(), question);
    }

    private record User(UUID id, Cookie cookie) {}
    private record Round(UUID session, UUID sessionQuestion, Cookie cookie) {
        String route() {return "/api/v1/sessions/" + session;}
        String answerRoute() {return route() + "/questions/" + sessionQuestion + "/answers";}
    }
    private record ScoreRun(UUID session, double total) {}
    private record Item(UUID id, double latest, double best, UUID session, Instant addedAt, Instant updatedAt) {}
}
