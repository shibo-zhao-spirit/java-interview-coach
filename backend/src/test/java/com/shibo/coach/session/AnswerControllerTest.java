package com.shibo.coach.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.shibo.coach.ai.AiClient;
import com.shibo.coach.ai.AiException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import static org.mockito.Mockito.doThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** 模块 5 回答提交、SSE 与幂等行为。每个用例使用独立分类和 IP。 */
@SpringBootTest
@AutoConfigureMockMvc
class AnswerControllerTest {

    @MockitoSpyBean private AiClient ai;
    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbcTemplate;

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void mockAnswerStreamsOrderedEventsAndAdvancesSession() throws Exception {
        String category = seedPublicQuestions(3);
        String ip = uniqueIp();
        CreatedSession created = createGuestSession(ip, category);
        String questionId = created.currentQuestionId();

        MvcResult response = postAnswer(ip, created.guestCookie(), created.sessionId(),
                questionId, "answer-" + UUID.randomUUID(), "本题的核心要点已说明，验证 mock 评分流程。");

        String eventBody = completeStream(response);
        assertTrue(eventBody.contains("event: status"), eventBody);

        int statusIndex = eventBody.indexOf("event: status");
        int tokenIndex = eventBody.indexOf("event: token");
        int scoreIndex = eventBody.indexOf("event: score");
        int doneIndex = eventBody.indexOf("event: done");
        assertTrue(statusIndex >= 0, eventBody);
        assertTrue(tokenIndex > statusIndex, eventBody);
        assertTrue(scoreIndex > tokenIndex, eventBody);
        assertTrue(doneIndex > scoreIndex, eventBody);
        assertTrue(eventBody.contains("\"mock\":true"), eventBody);

        MvcResult detail = mockMvc.perform(get("/api/v1/sessions/" + created.sessionId())
                        .cookie(created.guestCookie()).with(remote(ip)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode currentQuestion = json(detail).path("currentQuestion");
        assertEquals("SCORED", currentQuestion.path("status").asText());
        assertEquals("SCORED", currentQuestion.path("interactionStatus").asText());
        assertEquals(1, currentQuestion.path("answers").size());

        mockMvc.perform(post("/api/v1/sessions/" + created.sessionId()
                        + "/questions/" + questionId + "/next")
                        .cookie(created.guestCookie()).with(remote(ip)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentIndex").value(1));
    }

    @Test
    void replayDoesNotInsertAnswerOrChargeAiBudgetTwice() throws Exception {
        String category = seedPublicQuestions(3);
        String ip = uniqueIp();
        CreatedSession created = createGuestSession(ip, category);
        String questionId = created.currentQuestionId();
        String key = "answer-" + UUID.randomUUID();
        long before = totalCostMicros();

        completeStream(postAnswer(ip, created.guestCookie(), created.sessionId(),
                questionId, key, "核心要点，用于首次评分。"));

        long submissionsBeforeReplay = answerCount(created.sessionQuestionId());
        long budgetBeforeReplay = totalCostMicros();

        String replayBody = completeStream(postAnswer(ip, created.guestCookie(),
                        created.sessionId(), questionId, key, "重放请求中的正文不会替换原回答。"));

        assertTrue(replayBody.contains("event: score"), replayBody);
        assertTrue(replayBody.contains("event: done"), replayBody);
        assertEquals(1, submissionsBeforeReplay);
        assertEquals(submissionsBeforeReplay, answerCount(created.sessionQuestionId()));
        assertEquals(before, budgetBeforeReplay);
        assertEquals(budgetBeforeReplay, totalCostMicros());
    }

    @Test
    void rejectsOverlongAnswerAndMissingIdempotencyKey() throws Exception {
        String category = seedPublicQuestions(3);
        String ip = uniqueIp();
        CreatedSession created = createGuestSession(ip, category);
        String endpoint = answerPath(created.sessionId(), created.currentQuestionId());

        mockMvc.perform(post(endpoint)
                        .cookie(created.guestCookie()).with(remote(ip))
                        .header("Idempotency-Key", "long-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(
                                java.util.Map.of("answerText", "字".repeat(2001)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        mockMvc.perform(post(endpoint)
                        .cookie(created.guestCookie()).with(remote(ip))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"answerText\":\"有效回答\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void scoredQuestionRejectsAnswerWithNewIdempotencyKey() throws Exception {
        String category = seedPublicQuestions(3);
        String ip = uniqueIp();
        CreatedSession created = createGuestSession(ip, category);
        String questionId = created.currentQuestionId();

        completeStream(postAnswer(ip, created.guestCookie(), created.sessionId(),
                questionId, "first-" + UUID.randomUUID(), "先提交包含核心要点的回答。"));

        mockMvc.perform(post(answerPath(created.sessionId(), questionId))
                        .cookie(created.guestCookie()).with(remote(ip))
                        .header("Idempotency-Key", "new-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"answerText\":\"尝试再次回答\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("QUESTION_NOT_ANSWERABLE"));
    }

    @Test
    void requestWithoutGuestCookieCannotReadAnotherGuestsSession() throws Exception {
        String category = seedPublicQuestions(3);
        String ip = uniqueIp();
        CreatedSession created = createGuestSession(ip, category);

        mockMvc.perform(get("/api/v1/sessions/" + created.sessionId())
                        .with(remote(uniqueIp())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void guestCanOnlyFollowUpOnceOnFirstQuestion() throws Exception {
        String ip = uniqueIp();
        var created = createGuestSession(ip, seedPublicQuestions(3));
        String path = "/api/v1/sessions/" + created.sessionId();
        var guest = created.guestCookie();
        String id = created.sessionQuestionId();
        for (int i = 0; i < 3; i++) {
            String events = completeStream(postAnswer(ip, guest, created.sessionId(), id, "initial-" + i, "不知道"));
            if (i == 0) {
                assertTrue(events.contains("event: followup") && events.contains("\"maxFollowUps\":1"), events);
                String replay = completeStream(postAnswer(ip, guest, created.sessionId(), id, "initial-0", "不知道"));
                assertTrue(replay.contains("\"maxFollowUps\":1"), replay);
                events = completeStream(postAnswer(ip, guest, created.sessionId(), id, "reply", "仍然不会"));
            }
            assertTrue(events.contains("event: score") && !events.contains("event: followup"), events);
            var next = mockMvc.perform(post(path + "/questions/" + id + "/next").cookie(guest).with(remote(ip)))
                    .andExpect(status().isOk()).andReturn();
            id = json(next).at("/currentQuestion/id").asText();
        }
        mockMvc.perform(get(path + "/report").cookie(guest))
                .andExpect(jsonPath("$.questions[0].followUpCount").value(1))
                .andExpect(jsonPath("$.questions[1].followUpCount").value(0))
                .andExpect(jsonPath("$.questions[2].followUpCount").value(0));
    }

    @Test
    void partiallyScoredRoundCountsOnlyRatedQuestionsAndShowsUnratedReference() throws Exception {
        String ip = uniqueIp();
        CreatedSession created = createGuestSession(ip, seedPublicQuestions(3));
        String path = "/api/v1/sessions/" + created.sessionId();
        Cookie guest = created.guestCookie();
        String questionId = created.sessionQuestionId();
        doThrow(new AiException("unavailable")).when(ai)
                .evaluate(argThat(r -> "模拟服务失败".equals(r.currentAnswer())), any());
        for (int i = 0; i < 3; i++) {
            String events = completeStream(postAnswer(ip, guest, created.sessionId(),
                    questionId, "answer-" + i, i == 1 ? "模拟服务失败" : "核心要点"));
            assertTrue(events.contains(i == 1 ? "event: degraded" : "event: score"));
            MvcResult next = mockMvc.perform(post(path + "/questions/" + questionId + "/next")
                    .cookie(guest).with(remote(ip))).andExpect(status().isOk()).andReturn();
            questionId = json(next).at("/currentQuestion/id").asText();
        }
        mockMvc.perform(get(path + "/report").cookie(guest))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scoreStatus").value("PARTIAL"))
                .andExpect(jsonPath("$.totalScore").value(20))
                .andExpect(jsonPath("$.maxScore").value(30))
                .andExpect(jsonPath("$.scoredMaxScore").value(20))
                .andExpect(jsonPath("$.questions[1].result.scoreStatus").value("DEGRADED"))
                .andExpect(jsonPath("$.questions[1].result.totalScore").isEmpty())
                .andExpect(jsonPath("$.questions[1].result.oralSummary").value("口述版"));
    }

    @Test
    void followUpAnswerIsStoredAgainstItsFollowUpInteraction() throws Exception {
        String category = seedPublicQuestions(3);
        String ip = uniqueIp();
        CreatedSession created = createGuestSession(ip, category);
        UUID sessionQuestionId = UUID.fromString(created.sessionQuestionId());
        UUID followupId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO question_followups (
                    id, session_question_id, sequence_no, prompt, target_criteria_json
                ) VALUES (?, ?, ?, ?, ?)
                """,
                followupId, sessionQuestionId, 1, "请补充说明时间复杂度。",
                "[\"core\"]");
        jdbcTemplate.update(
                """
                UPDATE session_questions
                   SET status = 'FOLLOW_UP', active_interaction_id = ?, follow_up_count = 1
                 WHERE id = ?
                """,
                followupId, sessionQuestionId);

        String key = "followup-" + UUID.randomUUID();
        completeStream(postAnswer(ip, created.guestCookie(), created.sessionId(),
                created.currentQuestionId(), key, "补充说明复杂度的回答。"));

        Integer matchingAnswers = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM answer_submissions
                 WHERE session_question_id = ? AND kind = 'FOLLOW_UP'
                   AND sequence_no = 1 AND followup_id = ?
                """,
                Integer.class, sessionQuestionId, followupId);
        assertEquals(1, matchingAnswers);
    }

    private CreatedSession createGuestSession(String ip, String category) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/sessions")
                        .with(remote(ip))
                        .header("Idempotency-Key", "session-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(java.util.Map.of("category", category))))
                .andExpect(status().isCreated())
                .andReturn();
        Cookie guestCookie = result.getResponse().getCookie("guest_token");
        assertNotNull(guestCookie);

        JsonNode body = json(result);
        String sessionId = body.path("id").asText();
        JsonNode currentQuestion = body.path("currentQuestion");
        return new CreatedSession(
                sessionId,
                currentQuestion.path("id").asText(),
                currentQuestion.path("originalQuestion").path("questionId").asText(),
                guestCookie);
    }

    private MvcResult postAnswer(String ip, Cookie guestCookie, String sessionId,
                                    String questionId, String key, String answerText)
            throws Exception {
        return mockMvc.perform(post(answerPath(sessionId, questionId))
                .cookie(guestCookie)
                .with(remote(ip))
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(java.util.Map.of("answerText", answerText))))
                .andReturn();
    }

    private String answerPath(String sessionId, String questionId) {
        return "/api/v1/sessions/" + sessionId + "/questions/" + questionId + "/answers";
    }

    private String completeStream(MvcResult initial) throws Exception {
        MvcResult result = initial.getRequest().isAsyncStarted()
                ? mockMvc.perform(asyncDispatch(initial)).andReturn()
                : initial;
        assertEquals(200, result.getResponse().getStatus());
        return result.getResponse().getContentAsString();
    }

    private String seedPublicQuestions(int count) {
        String category = "cat-" + UUID.randomUUID();
        for (int i = 0; i < count; i++) {
            insertQuestion(category);
        }
        return category;
    }

    private void insertQuestion(String category) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO questions (
                    id, code, category, title, prompt, reference_answer, oral_summary,
                    visibility, owner_user_id, active, content_hash
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                id, "q-" + UUID.randomUUID(), category, "测试题", "题干",
                "参考答案", "口述版", "public", null, true,
                UUID.randomUUID().toString());
        jdbcTemplate.update(
                """
                INSERT INTO question_criteria (
                    id, question_id, code, description, weight, ambiguity_hint, sort_order
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                UUID.randomUUID(), id, "core", "核心要点", 10, "无", 0);
    }

    private long answerCount(String sessionQuestionId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM answer_submissions WHERE session_question_id = ?",
                Long.class, UUID.fromString(sessionQuestionId));
        return count == null ? 0 : count;
    }

    private long totalCostMicros() {
        Long used = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(used_micros), 0) FROM ai_cost_usage",
                Long.class);
        return used == null ? 0 : used;
    }

    private JsonNode json(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString());
    }

    private String uniqueIp() {
        UUID id = UUID.randomUUID();
        return "198.51." + (id.hashCode() & 0x7f) + "."
                + (((id.hashCode() >> 8) & 0xfe) | 1);
    }

    private RequestPostProcessor remote(String ip) {
        return request -> {
            request.setRemoteAddr(ip);
            return request;
        };
    }

    private record CreatedSession(String sessionId, String sessionQuestionId,
                                  String currentQuestionId, Cookie guestCookie) {
    }
}
