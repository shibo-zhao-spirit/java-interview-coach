package com.shibo.coach.session;

import com.shibo.coach.auth.TestMailbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * 模块 4 轮次与日限额：游客 3 题×1 轮、登录 5 题×5 轮（测试配置）。
 * 每个用例用独立分类和独立 IP，避免共享 H2 里其他用例的数据互相干扰。
 */
@SpringBootTest
@AutoConfigureMockMvc
class SessionControllerTest {

    @Autowired private MockMvc mockMvc;
    @Autowired TestMailbox mailbox;
    @Autowired private JdbcTemplate jdbcTemplate;

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void guestCreatesThreeQuestionSessionAndCanResumeWithCookie() throws Exception {
        String category = seedPublicQuestions(4);
        String ip = uniqueIp();

        MvcResult created = createRound(ip, "key-" + UUID.randomUUID(), category, null)
                .andExpect(status().isCreated())
                .andExpect(cookie().httpOnly("guest_token", true))
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.questionCount").value(3))
                .andExpect(jsonPath("$.questions.length()").value(3))
                .andExpect(jsonPath("$.remainingSessionsToday").value(0))
                .andExpect(jsonPath("$.currentQuestion.originalQuestion.prompt").isNotEmpty())
                .andExpect(jsonPath("$.currentQuestion.answers.length()").value(0))
                .andExpect(jsonPath("$.currentQuestion.followups.length()").value(0))
                .andReturn();
        String sessionId = json(created).path("id").asText();
        Cookie guest = created.getResponse().getCookie("guest_token");
        assertNotNull(guest);

        // 凭 guest_token 恢复；没有 Cookie 时统一 404，不泄漏轮次是否存在。
        mockMvc.perform(get("/api/v1/sessions/" + sessionId).cookie(guest).with(remote(ip)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(sessionId));
        mockMvc.perform(get("/api/v1/sessions/" + sessionId).with(remote(ip)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        // /config 带出进行中轮次，前端据此恢复。
        mockMvc.perform(get("/api/v1/config").cookie(guest).with(remote(ip)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeSessionId").value(sessionId))
                .andExpect(jsonPath("$.remainingSessionsToday").value(0));
    }

    @Test
    void idempotentReplayReturnsSameSessionAndActiveConflictCarriesId() throws Exception {
        String category = seedPublicQuestions(3);
        String ip = uniqueIp();
        String key = "key-" + UUID.randomUUID();

        MvcResult created = createRound(ip, key, category, null)
                .andExpect(status().isCreated())
                .andReturn();
        String sessionId = json(created).path("id").asText();
        Cookie guest = created.getResponse().getCookie("guest_token");

        // 同幂等键重放：200、同一轮次、不重复扣额度。
        createRound(ip, key, category, guest)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(sessionId))
                .andExpect(jsonPath("$.remainingSessionsToday").value(0));

        // 换幂等键再建：409 + activeSessionId。
        createRound(ip, "key-" + UUID.randomUUID(), category, guest)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACTIVE_SESSION_EXISTS"))
                .andExpect(jsonPath("$.activeSessionId").value(sessionId));
    }

    @Test
    void abandonDoesNotRefundDailyLimit() throws Exception {
        String category = seedPublicQuestions(3);
        String ip = uniqueIp();

        MvcResult first = createRound(ip, "key-" + UUID.randomUUID(), category, null)
                .andExpect(status().isCreated())
                .andReturn();
        Cookie guest = first.getResponse().getCookie("guest_token");
        String firstId = json(first).path("id").asText();

        mockMvc.perform(post("/api/v1/sessions/" + firstId + "/abandon")
                        .cookie(guest).with(remote(ip)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ABANDONED"))
                .andExpect(jsonPath("$.remainingSessionsToday").value(0));

        // 游客每天仅一轮，放弃后再次建轮返回 429 并带 Retry-After。
        createRound(ip, "key-" + UUID.randomUUID(), category, guest)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("DAILY_LIMIT_REACHED"))
                .andExpect(header().exists("Retry-After"));
    }

    @Test
    void signedInUserGetsFiveRoundsWithFiveQuestionsAndNoSixthRound() throws Exception {
        String ip = uniqueIp();
        String category = seedPublicQuestions(5);
        var registered = mockMvc.perform(post("/api/v1/auth/register").with(remote(ip))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mailbox.registration(mockMvc, UUID.randomUUID() + "@example.test", "strong-pass-123")))
                .andExpect(status().isCreated()).andReturn();
        Cookie session = registered.getResponse().getCookie("coach_session");
        for (int remaining = 4; remaining >= 0; remaining--) {
            var created = createRound(ip, "member-" + UUID.randomUUID(), category, session)
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.questionCount").value(5))
                    .andExpect(jsonPath("$.remainingSessionsToday").value(remaining)).andReturn();
            mockMvc.perform(post("/api/v1/sessions/" + json(created).path("id").asText() + "/abandon")
                    .cookie(session).with(remote(ip))).andExpect(status().isOk());
        }
        createRound(ip, "sixth", category, session).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("DAILY_LIMIT_REACHED"));
        mockMvc.perform(get("/api/v1/config").with(remote(ip)).cookie(session))
                .andExpect(jsonPath("$.remainingSessionsToday").value(0));
    }

    @Test
    void privateQuestionsInvisibleToGuestButOwnerGetsFive() throws Exception {
        String ip = uniqueIp();
        MvcResult registered = mockMvc.perform(post("/api/v1/auth/register")
                        .with(remote(ip))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mailbox.registration(mockMvc, "owner-" + UUID.randomUUID() + "@example.test",
                                "strong-pass-123")))
                .andExpect(status().isCreated())
                .andReturn();
        UUID ownerId = UUID.fromString(json(registered).path("id").asText());
        Cookie session = registered.getResponse().getCookie("coach_session");
        String category = "private-" + UUID.randomUUID();
        for (int i = 0; i < 5; i++) {
            insertQuestion(category, "private", ownerId);
        }

        // 游客在分类列表里看不到私有分类，按该分类建轮也只得到分类不存在。
        MvcResult categories = mockMvc.perform(get("/api/v1/categories").with(remote(uniqueIp())))
                .andExpect(status().isOk())
                .andReturn();
        assertFalse(categories.getResponse().getContentAsString().contains(category));
        createRound(uniqueIp(), "key-" + UUID.randomUUID(), category, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CATEGORY_NOT_FOUND"));

        // owner 登录建轮：5 题，全部来自自己的私有分类。
        MvcResult created = mockMvc.perform(post("/api/v1/sessions")
                        .cookie(session).with(remote(ip))
                        .header("Idempotency-Key", "key-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category\":\"" + category + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.questionCount").value(5))
                .andExpect(jsonPath("$.questions.length()").value(5))
                .andExpect(jsonPath("$.categoryFallback").value(false))
                .andReturn();
        for (JsonNode question : json(created).path("questions")) {
            assertEquals(category, question.path("category").asText());
            assertFalse(question.path("supplemented").asBoolean());
        }
    }

    @Test
    void categoryShortageIsSupplementedFromPublicAndMarked() throws Exception {
        String category = seedPublicQuestions(1);
        seedPublicQuestions(3); // 保证公开补充池有题
        String ip = uniqueIp();

        MvcResult created = createRound(ip, "key-" + UUID.randomUUID(), category, null)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.questionCount").value(3))
                .andExpect(jsonPath("$.categoryFallback").value(true))
                .andExpect(jsonPath("$.supplementedQuestionCount").value(2))
                .andReturn();
        int inCategory = 0;
        for (JsonNode question : json(created).path("questions")) {
            if (category.equals(question.path("category").asText())) {
                inCategory++;
                assertFalse(question.path("supplemented").asBoolean());
            } else {
                assertTrue(question.path("supplemented").asBoolean());
            }
        }
        assertEquals(1, inCategory);
    }

    @Test
    void nextRequiresSettledQuestionAndRepeatDoesNotSkip() throws Exception {
        String category = seedPublicQuestions(3);
        String ip = uniqueIp();
        MvcResult created = createRound(ip, "key-" + UUID.randomUUID(), category, null)
                .andExpect(status().isCreated())
                .andReturn();
        Cookie guest = created.getResponse().getCookie("guest_token");
        JsonNode body = json(created);
        String sessionId = body.path("id").asText();
        String firstQuestionId = body.path("currentQuestion").path("id").asText();

        // 当前题未结算时 next 被拒绝。
        mockMvc.perform(post("/api/v1/sessions/" + sessionId
                        + "/questions/" + firstQuestionId + "/next")
                        .cookie(guest).with(remote(ip)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("QUESTION_NOT_SETTLED"));

        // 模拟模块 6 评分落库后 next 前进一题；重复调用不跳题。
        jdbcTemplate.update(
                "UPDATE session_questions SET status = 'SCORED', score_status = 'SCORED',"
                        + " total_score = 8 WHERE id = ?",
                UUID.fromString(firstQuestionId));
        mockMvc.perform(post("/api/v1/sessions/" + sessionId
                        + "/questions/" + firstQuestionId + "/next")
                        .cookie(guest).with(remote(ip)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentIndex").value(1));
        mockMvc.perform(post("/api/v1/sessions/" + sessionId
                        + "/questions/" + firstQuestionId + "/next")
                        .cookie(guest).with(remote(ip)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentIndex").value(1));
    }

    @Test
    void missingIdempotencyKeyIsRejected() throws Exception {
        mockMvc.perform(post("/api/v1/sessions")
                        .with(remote(uniqueIp()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    private org.springframework.test.web.servlet.ResultActions createRound(
            String ip, String key, String category, Cookie identity) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/v1/sessions")
                .with(remote(ip))
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(category == null ? "{}" : "{\"category\":\"" + category + "\"}");
        if (identity != null) {
            request.cookie(identity);
        }
        return mockMvc.perform(request);
    }

    private String seedPublicQuestions(int count) {
        String category = "cat-" + UUID.randomUUID();
        for (int i = 0; i < count; i++) {
            insertQuestion(category, "public", null);
        }
        return category;
    }

    private void insertQuestion(String category, String visibility, UUID ownerId) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO questions (
                    id, code, category, title, prompt, reference_answer, oral_summary,
                    visibility, owner_user_id, active, content_hash
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                id, "q-" + UUID.randomUUID(), category, "测试题", "题干",
                "参考答案", "口述版", visibility, ownerId, true,
                UUID.randomUUID().toString());
        jdbcTemplate.update(
                """
                INSERT INTO question_criteria (
                    id, question_id, code, description, weight, ambiguity_hint, sort_order
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                UUID.randomUUID(), id, "core", "核心要点", 10, "无", 0);
    }

    private JsonNode json(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString());
    }

    private String uniqueIp() {
        UUID id = UUID.randomUUID();
        return "198.51." + (id.hashCode() & 0x7f) + "." + ((id.hashCode() >> 8) & 0xfe | 1);
    }

    private RequestPostProcessor remote(String ip) {
        return request -> {
            request.setRemoteAddr(ip);
            return request;
        };
    }
}
