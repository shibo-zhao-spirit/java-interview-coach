package com.shibo.coach.session;

import com.shibo.coach.auth.TestMailbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.ai.AiClient;
import com.shibo.coach.ai.AiClient.AiRequest;
import com.shibo.coach.ai.AiClient.AiResult;
import com.shibo.coach.ai.AiClient.CriterionScore;
import com.shibo.coach.ai.AiException;
import jakarta.servlet.http.Cookie;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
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
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:followups;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "app.user-questions-per-session=1", "app.ai.daily-budget=1"
})
@AutoConfigureMockMvc
class FollowUpFlowTest {
    @Autowired MockMvc mvc;
    @Autowired TestMailbox mailbox;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired AnswerService answers;
    @MockitoBean AiClient ai;

    private Cookie member;
    private UUID userId;
    private String session;
    private String id;
    private String url;
    private String question;

    @BeforeEach
    void create() throws Exception {
        UUID q = UUID.randomUUID();
        db.update("""
                INSERT INTO questions (id, code, category, title, prompt, reference_answer,
                    oral_summary, visibility, content_hash)
                VALUES (?, ?, ?, '集合', '解释桶定位和冲突处理', '参考答案', '口述版', 'public', 'hash')
                """, q, q.toString(), q.toString());
        db.update("""
                INSERT INTO question_criteria (id, question_id, code, description, weight, ambiguity_hint, sort_order)
                VALUES (?, ?, 'bucket', '桶定位', 3, '没说明如何定位', 0),
                       (?, ?, 'collision', '冲突处理', 2, '只提到冲突', 1)
                """, UUID.randomUUID(), q, UUID.randomUUID(), q);
        var registered = mvc.perform(post("/api/v1/auth/register").with(r -> { r.setRemoteAddr(q.toString()); return r; })
                .contentType(MediaType.APPLICATION_JSON)
                .content(mailbox.registration(mvc, q + "@example.test", "test-pass-123")))
                .andExpect(status().isCreated()).andReturn();
        member = registered.getResponse().getCookie("coach_session");
        userId = UUID.fromString(body(registered).path("id").asText());
        MvcResult created = mvc.perform(post("/api/v1/sessions").cookie(member).header("Idempotency-Key", q)
                        .with(r -> { r.setRemoteAddr(q.toString()); return r; })
                        .contentType(MediaType.APPLICATION_JSON).content("{\"category\":\"" + q + "\"}"))
                .andExpect(status().isCreated()).andReturn();
        JsonNode view = body(created);
        session = view.get("id").asText();
        id = view.at("/currentQuestion/id").asText();
        url = "/api/v1/sessions/" + session;
        question = url + "/questions/" + id;
        when(ai.evaluate(any(), any())).thenAnswer(call -> assess(call.getArgument(0)));
    }

    private AiResult assess(AiRequest request) {
        String combined = String.join("\n", request.historyAnswers()) + "\n" + request.currentAnswer();
        boolean located = combined.contains("哈希定位");
        boolean resolved = combined.contains("链表");
        return new AiResult(List.of(
                new CriterionScore("collision", resolved ? 4 : 0, resolved ? "链表" : "", !resolved),
                new CriterionScore("bucket", located ? 5 : 0, located ? "哈希定位" : "", !located)),
                999, 10, 5, true, !located ? "bucket" : !resolved ? "collision" : null);
    }

    @Test
    void highScoreUsesGeneratedProbeOnceAndIgnoresModelTotal() throws Exception {
        doAnswer(call -> {
            AiRequest request = call.getArgument(0);
            var criteria = assess(request).criteria();
            return new AiResult(criteria, 999, 10, 5, false, null, AiClient.QuestionKind.MECHANISM,
                    new AiClient.Probe("bucket", "桶定位时为何可以使用位运算？"),
                    request.deepTarget() == null ? null : new AiClient.DeepGrade(5, "容量为二的幂"));
        }).when(ai).evaluate(any(), any());
        assertThat(submit("full", "哈希定位，链表解决冲突")).contains("event: followup", "桶定位时为何可以使用位运算？");
        assertThat(submit("depth", "容量为二的幂")).contains("SCORING", "event: score", "event: done")
                .doesNotContain("event: followup");
        JsonNode state = current();
        assertThat(state.get("followups")).hasSize(1);
        assertThat(state.at("/result/totalScore").asDouble()).isEqualTo(4.6);
        assertThat(state.at("/result/score/0/evidence").asText()).isEqualTo("哈希定位");
        assertThat(state.at("/result/score/0/deepEvidence").asText()).isEqualTo("容量为二的幂");
        verify(ai, times(2)).evaluate(any(), any());
    }

    @Test
    void oneMissingPointOnlyOneFollowupThenCombinedScoreInReport() throws Exception {
        String first = submit("initial", "哈希定位");
        assertThat(first).contains("GENERATING_FOLLOW_UP", "event: followup", "冲突处理", "event: done")
                .doesNotContain("桶定位", "event: score", "参考答案");
        JsonNode waiting = current();
        assertThat(waiting.at("/followups/0/targetCriteria").toString()).isEqualTo("[\"collision\"]");
        assertThat(waiting.get("result").isNull()).isTrue();
        mvc.perform(get(url + "/report").cookie(member)).andExpect(status().isConflict());
        String second = submit("reply", "用链表");
        assertThat(second).contains("event: score").doesNotContain("event: followup");
        JsonNode result = current().get("result");
        assertThat(result.get("totalScore").asDouble()).isEqualTo(4.6);
        assertThat(result.at("/score/0/supplemented").booleanValue()).isFalse();
        assertThat(result.at("/score/1/supplemented").booleanValue()).isTrue();
        assertThat(result.at("/score/1/supplementedAt").intValue()).isOne();
        JsonNode report = finish();
        assertThat(report.get("totalScore").asDouble()).isEqualTo(4.6);
        assertThat(report.at("/questions/0/result")).isEqualTo(result);
        mvc.perform(get(url + "/report")).andExpect(status().isNotFound());
        verify(ai, times(2)).evaluate(any(), any());
    }

    @Test
    void twoUnansweredFollowupsStopWithMissingPoint() throws Exception {
        assertThat(submit("initial", "暂时想不到")).contains("桶定位");
        String firstId = current().get("activeInteractionId").asText();
        assertThat(submit("one", "不知道", firstId)).contains("event: followup", "冲突处理").doesNotContain("桶定位");
        String secondId = current().get("activeInteractionId").asText();
        assertThat(secondId).isNotEqualTo(firstId);
        assertThat(submit("two", "不知道", secondId)).contains("SCORING", "event: score")
                .doesNotContain("event: followup", "GENERATING_FOLLOW_UP");
        JsonNode state = current();
        assertThat(state.get("followups")).hasSize(2);
        assertThat(state.get("answers")).hasSize(3);
        assertThat(state.at("/result/totalScore").asDouble()).isZero();
        assertThat(state.at("/result/score/1/missing").asBoolean()).isTrue();
        assertThat(state.at("/result/score/1/description").asText()).isEqualTo("冲突处理");
        mvc.perform(post(question + "/answers").cookie(member).header("Idempotency-Key", "third")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"answerText\":\"再来一次\"}"))
                .andExpect(status().isConflict());
        verify(ai, times(3)).evaluate(any(), any());
    }

    @Test
    void disconnectBeforeFirstEventStillRestoresTimelineAndContinues() throws Exception {
        var prepared = answers.prepare(UUID.fromString(session), UUID.fromString(id),
                userId, null, "original", "哈希定位", null, "127.0.0.1");
        JsonNode processing = current();
        assertThat(processing.get("status").asText()).isEqualTo("PROCESSING");
        assertThat(processing.get("interactionStatus").asText()).isEqualTo("ASSESSING");
        assertThat(processing.get("activeInteractionId")).isEqualTo(processing.at("/answers/0/id"));
        answers.stream(prepared).writeTo(new OutputStream() {
            public void write(int b) throws IOException { throw new IOException("disconnected"); }
        });
        JsonNode waiting = current();
        assertThat(waiting.get("interactionStatus").asText()).isEqualTo("FOLLOW_UP");
        assertThat(waiting.at("/originalQuestion/prompt").asText()).isEqualTo("解释桶定位和冲突处理");
        assertThat(waiting.at("/answers/0/answerText").asText()).isEqualTo("哈希定位");
        assertThat(waiting.at("/followups/0/id")).isEqualTo(waiting.get("activeInteractionId"));
        assertThat(waiting.toString()).doesNotContain("参考答案", "口述版");
        submit("one", "用链表", waiting.get("activeInteractionId").asText());
        JsonNode completed = current();
        assertThat(completed.at("/answers/1/followupId")).isEqualTo(waiting.get("activeInteractionId"));
        assertThat(completed.get("status").asText()).isEqualTo("SCORED");
        verify(ai, times(2)).evaluate(any(), any());
    }

    @Test
    void concurrentRetriesReplayOriginalInteractionAndChargeOnce() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return assess(call.getArgument(0));
        }).when(ai).evaluate(any(), any());
        long before = used();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> submit("same", "哈希定位"));
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(submit("same", "哈希定位")).contains("PROCESSING");
            } finally {
                release.countDown();
            }
            assertThat(first.get()).contains("event: followup");
        }
        String original = current().get("activeInteractionId").asText();
        assertThat(submit("same", "哈希定位")).contains(original);
        assertThat(submit("new-key", "哈希定位")).contains(original);
        assertThat(current().get("answers")).hasSize(1);
        assertThat(current().get("followups")).hasSize(1);
        assertThat(used() - before).isEqualTo(60);
        verify(ai).evaluate(any(), any());
        submit("reply", "链表", original);
        finish();
        assertThat(submit("same", "哈希定位")).contains(original, "event: followup")
                .doesNotContain("event: score");
        assertThat(used() - before).isEqualTo(120);
        verify(ai, times(2)).evaluate(any(), any());
    }

    @Test
    void modelFailureFallsBackToUnscoredReferenceAndCanFinish() throws Exception {
        doThrow(new AiException("timeout")).when(ai).evaluate(any(), any());
        assertThat(submit("initial", "哈希定位")).contains("event: degraded", "参考答案", "event: done");
        assertThat(current().at("/result/totalScore").isNull()).isTrue();
        JsonNode report = finish();
        assertThat(report.get("scoreStatus").asText()).isEqualTo("DEGRADED");
        assertThat(report.get("totalScore").isNull()).isTrue();
    }

    @Test
    void aSingleVaguePointIsNeverAskedTwice() throws Exception {
        doReturn(new AiResult(List.of(new CriterionScore("bucket", 5, "哈希定位", false),
                        new CriterionScore("collision", 2, "冲突", false)), 100, 10, 5, true, "collision"))
                .doAnswer(call -> assess(call.getArgument(0))).when(ai).evaluate(any(), any());
        assertThat(submit("vague", "哈希定位，有冲突")).contains("event: followup", "冲突处理");
        assertThat(submit("one", "暂时不确定")).contains("event: score").doesNotContain("event: followup");
        assertThat(current().at("/result/score/1/missing").asBoolean()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"bucket", "unknown", ""})
    void invalidFollowupTargetFallsBackToActualGap(String candidate) throws Exception {
        doReturn(new AiResult(List.of(new CriterionScore("bucket", 5, "哈希定位", false),
                new CriterionScore("collision", 0, "", true)), 100, 10, 5, true, candidate))
                .when(ai).evaluate(any(), any());
        assertThat(submit("initial", "哈希定位")).contains("event: followup", "冲突处理").doesNotContain("桶定位");
        assertThat(submit("reply", "不知道")).contains("event: score");
        assertThat(current().at("/result/totalScore").asDouble()).isEqualTo(3);
    }

    @Test
    void unresolvedFirstGapMovesToAnotherGapAndRejectsStaleReply() throws Exception {
        submit("initial", "暂时想不到");
        String first = current().get("activeInteractionId").asText();
        doReturn(new AiResult(List.of(new CriterionScore("bucket", 0, "", true),
                new CriterionScore("collision", 0, "", true)), 0, 10, 5, true, "collision"))
                .when(ai).evaluate(any(), any());
        assertThat(submit("one", "不知道", first)).contains("冲突处理").doesNotContain("桶定位");
        mvc.perform(post(question + "/answers").cookie(member).header("Idempotency-Key", "stale")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("answerText", "迟到的回答", "followupId", first))))
                .andExpect(status().isConflict());
        assertThat(current().get("answers")).hasSize(2);
        verify(ai, times(2)).evaluate(any(), any());
    }

    @Test
    void invalidCriteriaDegradeWithoutFabricatingScore() throws Exception {
        var invalid = new CriterionScore("collision", 6, "链表", false);
        doReturn(new AiResult(List.of(invalid, invalid), 100, 10, 5, true, null))
                .when(ai).evaluate(any(), any());
        assertThat(submit("initial", "链表")).contains("event: degraded", "参考答案", "event: done")
                .doesNotContain("event: score", "event: followup");
        assertThat(current().at("/result/score").isNull()).isTrue();
    }

    @Test
    void noBudgetOnFollowupReturnsReferenceAndNeverCallsAiAgain() throws Exception {
        submit("initial", "哈希定位");
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        long before = used();
        db.update("UPDATE ai_cost_usage SET used_micros=1000000 WHERE usage_date=?", today);
        try {
            String response = submit("reply", "链表");
            assertThat(response).contains("AI_BUDGET_EXCEEDED", "参考答案", "event: done")
                    .doesNotContain("event: followup", "event: score");
            assertThat(current().get("status").asText()).isEqualTo("DEGRADED");
            assertThat(submit("reply", "链表")).contains("AI_BUDGET_EXCEEDED");
            assertThat(used()).isEqualTo(1000000);
            assertThat(db.queryForObject("SELECT reserved_micros FROM ai_cost_usage WHERE usage_date=?",
                    Long.class, today)).isZero();
            verify(ai).evaluate(any(), any());
        } finally {
            db.update("UPDATE ai_cost_usage SET used_micros=? WHERE usage_date=?", before, today);
        }
    }

    @Test
    void reachingBudgetDuringAssessmentScoresWithoutInvitingAnotherReply() throws Exception {
        long remaining = 1000000 - used();
        doReturn(new AiResult(List.of(new CriterionScore("bucket", 5, "哈希定位", false),
                new CriterionScore("collision", 0, "", true)), 999, (int) (remaining / 2), 0, true, "collision"))
                .when(ai).evaluate(any(), any());
        try {
            assertThat(submit("initial", "哈希定位")).contains("event: score").doesNotContain("event: followup");
            assertThat(current().at("/result/totalScore").asDouble()).isEqualTo(3);
            assertThat(used()).isEqualTo(1000000);
        } finally {
            db.update("UPDATE ai_cost_usage SET used_micros=?, breaker_state='CLOSED', breaker_reason=NULL, retry_at=NULL WHERE usage_date=?",
                    1000000 - remaining,
                    LocalDate.now(ZoneId.of("Asia/Shanghai")));
        }
    }

    @Test
    void lateModelCannotOverwriteTimeoutOrLeaveAnOrphanPrompt() throws Exception {
        doAnswer(call -> {
            db.update("UPDATE session_questions SET processing_started_at=? WHERE id=?",
                    Instant.now().minusSeconds(3600), UUID.fromString(id));
            answers.expireStalledAnswers();
            return assess(call.getArgument(0));
        }).when(ai).evaluate(any(), any());
        long before = used();
        String original = submit("late", "哈希定位");
        assertDegradedOnce(original, "AI_TIMEOUT");
        assertThat(used() - before).isEqualTo(60);
        assertThat(current().get("followups")).isEmpty();
        assertThat(current().at("/result/degradedCode").asText()).isEqualTo("AI_TIMEOUT");
        assertDegradedOnce(submit("late", "哈希定位"), "AI_TIMEOUT");
        assertThat(used() - before).isEqualTo(60);
        assertThat(finish().get("totalScore").isNull()).isTrue();
        verify(ai).evaluate(any(), any());
    }

    @Test
    void paidTimeoutAndSameKeyReplayGiveOneDegradedTerminalWithoutASecondCharge() throws Exception {
        doThrow(new AiException.TimedOut(new java.util.concurrent.TimeoutException()))
                .when(ai).evaluate(any(), any());
        long before = used();
        assertDegradedOnce(submit("timedout", "哈希定位"), "AI_TIMEOUT");
        long charge = used() - before;
        assertThat(charge).isGreaterThan(2048 * 8L);
        assertDegradedOnce(submit("timedout", "哈希定位"), "AI_TIMEOUT");
        assertThat(used() - before).isEqualTo(charge);
        verify(ai).evaluate(any(), any());
        assertThat(finish().get("scoreStatus").asText()).isEqualTo("DEGRADED");
    }

    @Test
    void queuedExpiredProcessingDoesNotCallProviderOrReserveMoney() throws Exception {
        var prepared = answers.prepare(UUID.fromString(session), UUID.fromString(id), userId, null, "queued", "哈希定位", null, "127.0.0.1");
        db.update("UPDATE session_questions SET processing_started_at=? WHERE id=?",
                Instant.now().minusSeconds(3600), UUID.fromString(id));
        long before = used();
        var output = new ByteArrayOutputStream();
        answers.stream(prepared).writeTo(output);
        assertDegradedOnce(output.toString(StandardCharsets.UTF_8), "AI_TIMEOUT");
        assertDegradedOnce(submit("queued", "哈希定位"), "AI_TIMEOUT");
        assertThat(used()).isEqualTo(before);
        verify(ai, never()).evaluate(any(), any());
    }

    private void assertDegradedOnce(String stream, String code) {
        assertThat(stream).contains(code, "参考答案", "\"status\":\"DEGRADED\"")
                .doesNotContain("event: followup", "event: score", "\"totalScore\":");
        assertThat(stream.split("event: degraded", -1)).hasSize(2);
        assertThat(stream.split("event: done", -1)).hasSize(2);
        assertThat(stream.indexOf("event: degraded")).isLessThan(stream.indexOf("event: done"));
    }

    @Test
    void twoRequestsRacingToClaimTheSameTurnHaveOneWinner() throws Exception {
        var start = new CountDownLatch(1);
        var sessionId = UUID.fromString(session);
        var questionId = UUID.fromString(id);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var requests = java.util.stream.IntStream.range(0, 6).mapToObj(i -> threads.submit(() -> {
                start.await();
                return answers.prepare(sessionId, questionId, userId, null,
                        "same-key", "哈希定位", null, "127.0.0.1");
            })).toList();
            start.countDown();
            int winners = 0;
            for (var request : requests) {
                var submission = request.get(5, TimeUnit.SECONDS);
                if (!submission.replay()) {
                    winners++;
                    answers.stream(submission).writeTo(OutputStream.nullOutputStream());
                }
            }
            assertThat(winners).isOne();
        }
        assertThat(current().get("answers")).hasSize(1);
        assertThat(current().get("followups")).hasSize(1);
        verify(ai).evaluate(any(), any());
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private JsonNode current() throws Exception {
        return body(mvc.perform(get(url).cookie(member).with(r -> { r.setRemoteAddr("192.0.2.1"); return r; }))
                .andExpect(status().isOk()).andReturn()).get("currentQuestion");
    }

    private JsonNode finish() throws Exception {
        mvc.perform(post(question + "/next").cookie(member)).andExpect(status().isOk());
        return body(mvc.perform(get(url + "/report").cookie(member)).andExpect(status().isOk()).andReturn());
    }

    private String submit(String key, String text) throws Exception {
        return submit(key, text, null);
    }

    private String submit(String key, String text, String followup) throws Exception {
        var payload = followup == null ? Map.of("answerText", text)
                : Map.of("answerText", text, "followupId", followup);
        var response = mvc.perform(post(question + "/answers").cookie(member).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload)))
                .andExpect(status().isOk()).andReturn();
        return mvc.perform(asyncDispatch(response)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private long used() {
        return db.queryForObject("SELECT COALESCE(SUM(used_micros), 0) FROM ai_cost_usage", Long.class);
    }
}
