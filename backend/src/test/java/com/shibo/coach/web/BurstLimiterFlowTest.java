package com.shibo.coach.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.ai.AiClient;
import com.shibo.coach.auth.ApiException;
import com.shibo.coach.auth.TokenHasher;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:burst-test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "app.burst.window-seconds=60", "app.burst.start-limit=1",
        "app.burst.answer-limit=1", "app.burst.login-limit=1",
        "app.guest-questions-per-session=1"
})
@AutoConfigureMockMvc
class BurstLimiterFlowTest {
    private static final Instant START = Instant.parse("2042-06-01T12:00:43Z");
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired BurstLimiter limiter;
    @Autowired MutableClock clock;
    @MockitoBean AiClient ai;

    @BeforeEach
    void reset() {
        clock.now.set(START);
        db.update("DELETE FROM api_burst_usage");
    }

    @Test
    void loginLimitsBySocketAddressRatherThanClientSuppliedHeaders() throws Exception {
        String client = "203.0.113.11";
        mvc.perform(login(client)).andExpect(status().isUnauthorized());
        mvc.perform(login(client).header("X-Forwarded-For", "198.51.100.71")
                .header("Forwarded", "for=198.51.100.72"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "17"))
                .andExpect(jsonPath("$.code").value("BURST_RATE_LIMITED"));
        mvc.perform(login("203.0.113.12")).andExpect(status().isUnauthorized());
        clock.now.set(START.plusSeconds(16));
        mvc.perform(login(client)).andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "1"));
        clock.now.set(START.plusSeconds(17));
        mvc.perform(login(client)).andExpect(status().isUnauthorized());
        assertThat(db.queryForObject("SELECT COUNT(*) FROM api_burst_usage WHERE route='LOGIN' AND ip_hash=?",
                Integer.class, TokenHasher.sha256Hex(client))).isEqualTo(2);
    }

    @Test
    void startReplayAndDifferentRouteDoNotConsumeTheStartLimit() throws Exception {
        String ip = "203.0.113.21";
        UUID category = seedQuestion();
        var created = mvc.perform(create(ip, category, "start-1"))
                .andExpect(status().isCreated()).andReturn().getResponse();
        var cookie = created.getCookie("guest_token");
        mvc.perform(create(ip, category, "start-1").cookie(cookie)).andExpect(status().isOk());
        mvc.perform(create(ip, category, "start-2"))
                .andExpect(status().isTooManyRequests()).andExpect(header().string("Retry-After", "17"));
        mvc.perform(login(ip)).andExpect(status().isUnauthorized());
    }

    @Test
    void limitedNewAnswerDoesNotPersistOrCallProviderButReplayAndResumeStillWork() throws Exception {
        when(ai.evaluate(any(), any())).thenReturn(
                new AiClient.AiResult(List.of(new AiClient.CriterionScore("p", 0, "", true)),
                        0, 10, 5, true, "p"));
        String ip = "203.0.113.31";
        UUID category = seedQuestion();
        var created = mvc.perform(create(ip, category, "start"))
                .andExpect(status().isCreated()).andReturn().getResponse();
        var session = json.readTree(created.getContentAsByteArray());
        Cookie cookie = created.getCookie("guest_token");
        String path = "/api/v1/sessions/" + session.get("id").asText();
        String answerPath = path + "/questions/" + session.at("/currentQuestion/id").asText() + "/answers";
        long before = used();
        var first = mvc.perform(answer(ip, answerPath, cookie, "first", "{\"answerText\":\"初答\"}"))
                .andExpect(status().isOk()).andReturn();
        assertThat(mvc.perform(asyncDispatch(first)).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8)).contains("event: followup");
        var replay = mvc.perform(answer(ip, answerPath, cookie, "first", "{\"answerText\":\"初答\"}"))
                .andExpect(status().isOk()).andReturn();
        assertThat(mvc.perform(asyncDispatch(replay)).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8)).contains("event: followup");
        var detail = mvc.perform(get(path).cookie(cookie)).andExpect(status().isOk()).andReturn();
        String followup = json.readTree(detail.getResponse().getContentAsByteArray())
                .at("/currentQuestion/activeInteractionId").asText();
        String followupAnswer = "{\"answerText\":\"追答\",\"followupId\":\"" + followup + "\"}";
        mvc.perform(answer(ip, answerPath, cookie, "second", followupAnswer))
                .andExpect(status().isTooManyRequests()).andExpect(header().string("Retry-After", "17"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("BURST_RATE_LIMITED"));
        mvc.perform(get(path).cookie(cookie)).andExpect(status().isOk())
                .andExpect(jsonPath("$.currentQuestion.answers.length()").value(1));
        verify(ai).evaluate(any(), any());
        assertThat(used() - before).isEqualTo(15);
        clock.now.set(START.plusSeconds(17));
        var allowed = mvc.perform(answer(ip, answerPath, cookie, "second", followupAnswer))
                .andExpect(status().isOk()).andReturn();
        mvc.perform(asyncDispatch(allowed)).andExpect(status().isOk());
        verify(ai, times(2)).evaluate(any(), any());
    }

    @Test
    void firstConcurrentBucketAcceptsOnlyOneAndExpiredRowsArePruned() throws Exception {
        var begin = new CountDownLatch(1);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = java.util.stream.IntStream.range(0, 8).mapToObj(i -> threads.submit(() -> {
                begin.await();
                try {
                    limiter.check(BurstLimiter.Route.LOGIN, "203.0.113.41");
                    return true;
                } catch (ApiException exceeded) {
                    assertThat(exceeded.status().value()).isEqualTo(429);
                    return false;
                }
            })).toList();
            begin.countDown();
            int accepted = 0;
            for (var result : results) {
                if (result.get(10, TimeUnit.SECONDS)) accepted++;
            }
            assertThat(accepted).isEqualTo(1);
        }
        long thisWindow = START.getEpochSecond() - 43;
        db.update("INSERT INTO api_burst_usage(window_start, route, ip_hash, hits) VALUES (?, 'START', ?, 1)",
                thisWindow - 120, TokenHasher.sha256Hex("203.0.113.42"));
        db.update("INSERT INTO api_burst_usage(window_start, route, ip_hash, hits) VALUES (?, 'START', ?, 1)",
                thisWindow - 60, TokenHasher.sha256Hex("203.0.113.42"));
        limiter.cleanup();
        assertThat(db.queryForList("SELECT window_start FROM api_burst_usage ORDER BY window_start", Long.class))
                .containsExactly(thisWindow - 60, thisWindow);
    }

    private MockHttpServletRequestBuilder login(String ip) {
        return post("/api/v1/auth/login").with(r -> { r.setRemoteAddr(ip); return r; })
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"unknown@example.test\",\"password\":\"fixture123\"}");
    }

    private MockHttpServletRequestBuilder create(String ip, UUID category, String key) {
        return post("/api/v1/sessions").with(r -> { r.setRemoteAddr(ip); return r; })
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("{\"category\":\"" + category + "\"}");
    }

    private MockHttpServletRequestBuilder answer(String ip, String path, Cookie cookie, String key, String body) {
        return post(path).with(r -> { r.setRemoteAddr(ip); return r; }).cookie(cookie)
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM).content(body);
    }

    private long used() {
        return db.queryForObject("SELECT COALESCE(SUM(used_units), 0) FROM ai_budget_usage", Long.class);
    }

    private UUID seedQuestion() {
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO questions(id,code,category,title,prompt,reference_answer,oral_summary,visibility,content_hash)
                VALUES (?, ?, ?, '题目', '问题', '参考答案', '口述', 'public', 'fixture')
                """, id, id.toString(), id.toString());
        db.update("""
                INSERT INTO question_criteria(id,question_id,code,description,weight,ambiguity_hint,sort_order)
                VALUES (?, ?, 'p', '要点', 5, '不完整', 0)
                """, UUID.randomUUID(), id);
        return id;
    }

    @TestConfiguration
    static class TestClock {
        @Bean @Primary MutableClock burstTestClock() { return new MutableClock(); }
    }

    static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(START);
        @Override public Instant instant() { return now.get(); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
    }
}
