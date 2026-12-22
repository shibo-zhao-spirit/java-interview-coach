package com.shibo.coach.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.config.AppProperties;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.Cookie;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:provider;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "app.guest-questions-per-session=1", "app.ai.breaker-failure-threshold=1"
})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class ProviderFlowTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @MockitoBean AiClient client;
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicReference<JsonNode> payload = new AtomicReference<>();
    private final String marker = "test-" + UUID.randomUUID();
    private HttpServer stub;
    private String question;
    private Cookie guest;

    @BeforeEach
    void start() throws Exception {
        db.update("DELETE FROM ai_cost_usage");
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.start();
        String endpoint = "http://127.0.0.1:" + stub.getAddress().getPort() + "/compatible-mode/v1/";
        var props = new AppProperties("Asia/Shanghai", 3, 1, 5, 5, "", 7, false,
                new AppProperties.Ai(endpoint, "deepseek-v4.1-flash", 1, "1"));
        var adapter = AiConfiguration.create(marker, props, new PromptBuilder(json), json);
        when(client.evaluate(any(), any())).thenAnswer(call -> adapter.evaluate(call.getArgument(0), call.getArgument(1)));

        UUID q = UUID.randomUUID();
        db.update("""
                INSERT INTO questions(id,code,category,title,prompt,reference_answer,oral_summary,visibility,content_hash)
                VALUES (?, ?, ?, '示例', 'HashMap 线程安全性和替代方案', '参考答案', '口述示例', 'public', 'fixture')
                """, q, q.toString(), q.toString());
        db.update("""
                INSERT INTO question_criteria(id,question_id,code,description,weight,ambiguity_hint,sort_order)
                VALUES (?, ?, 'safety', '说明 HashMap 线程安全性及替代方案', 5, '遗漏替代方案', 0)
                """, UUID.randomUUID(), q);
        var response = mvc.perform(post("/api/v1/sessions").with(r -> {r.setRemoteAddr(q.toString()); return r;})
                .header("Idempotency-Key", q).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("category", q)))).andExpect(status().isCreated())
                .andReturn().getResponse();
        guest = response.getCookie("guest_token");
        var session = json.readTree(response.getContentAsByteArray());
        question = "/api/v1/sessions/" + session.path("id").asText() + "/questions/"
                + session.at("/currentQuestion/id").asText();
    }

    @AfterEach
    void stop() {
        stub.stop(0);
    }

    private void respond(int status, String error, String... replies) {
        stub.createContext("/compatible-mode/v1/chat/completions", exchange -> {
            try (exchange) {
                int index = calls.getAndIncrement();
                if (!("Bearer " + marker).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                payload.set(json.readTree(exchange.getRequestBody()));
                if (status == 0) {
                    exchange.sendResponseHeaders(200, 0);
                    try { Thread.sleep(1500); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                    return;
                }
                String response;
                if (status == 200) {
                    String fragment = json.writeValueAsString(Map.of("choices", List.of(Map.of("delta",
                            Map.of("reasoning_content", marker, "content", replies[index])))));
                    response = "data: " + fragment + "\n\ndata: {\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":20}}\n\ndata: [DONE]\n\n";
                } else {
                    response = json.writeValueAsString(Map.of("error", Map.of("code", error, "message", marker)));
                }
                byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
    }

    private String submit(String key, String answer) throws Exception {
        var pending = mvc.perform(post(question + "/answers").cookie(guest)
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("answerText", answer))))
                .andExpect(request().asyncStarted()).andReturn();
        return mvc.perform(asyncDispatch(pending)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private long used() {
        return db.queryForObject("SELECT used_micros FROM ai_cost_usage", Long.class);
    }

    @ParameterizedTest
    @CsvSource({"0,timeout,PROVIDER_UNAVAILABLE", "401,InvalidApiKey,ACCESS_DENIED",
            "403,Arrearage,INSUFFICIENT_BALANCE", "402,balance,INSUFFICIENT_BALANCE",
            "429,limited,PROVIDER_UNAVAILABLE", "200,malformed,PROVIDER_UNAVAILABLE"})
    void unavailableProviderReturnsReferenceOnce(int status, String code, String reason, CapturedOutput output)
            throws Exception {
        respond(status, code, "invalid json");
        String stream = submit("reply", "线程不安全");
        assertThat(stream).contains("event: degraded", "参考答案", "event: done",
                        status == 0 ? "AI_TIMEOUT" : "AI_UNAVAILABLE")
                .doesNotContain(marker, "event: score", "event: followup");
        long charged = used();
        if (status == 0) assertThat(charged).isGreaterThan(8L * DeepSeekAiClient.OUTPUT_LIMIT);
        else assertThat(charged).isEqualTo(status == 200 ? 360 : 0);
        assertThat(submit("reply", "线程不安全")).contains("event: degraded");
        assertThat(calls).hasValue(1);
        assertThat(used()).isEqualTo(charged);
        var config = mvc.perform(get("/api/v1/config")).andExpect(jsonPath("$.mockEnabled").value(false))
                .andExpect(jsonPath("$.aiAvailable").value(false))
                .andExpect(jsonPath("$.aiBreakerOpen").value(true))
                .andExpect(jsonPath("$.aiBreakerReason").value(reason))
                .andReturn().getResponse().getContentAsString();
        assertThat(config + output.getAll()).doesNotContain(marker);
    }

    @Test
    void partialCoverageGetsOneTargetedQuestionAndBothSourcesAreRetained(CapturedOutput output) throws Exception {
        respond(200, "", """
                {"kind":"MECHANISM","criteria":[{"code":"safety","score":3,"evidence":"线程不安全",
                "evidenceAt":0,"missing":true}],"followupCode":"safety",
                "probe":{"code":"safety","prompt":"并发时会选什么 HashMap 替代方案？"}}
                """, """
                {"kind":"MECHANISM","criteria":[{"code":"safety","score":5,"evidence":"用 ConcurrentHashMap",
                "evidenceAt":1,"missing":false}]}
                """);
        String first = submit("first", "线程不安全");
        assertThat(first).contains("event: followup", "并发时会选什么 HashMap 替代方案？", "\"mock\":false");
        var request = payload.get();
        assertThat(request.path("model").asText()).isEqualTo("deepseek-v4.1-flash");
        assertThat(request.path("enable_thinking").asBoolean(true)).isFalse();
        assertThat(request.at("/response_format/type").asText()).isEqualTo("json_object");
        assertThat(request.at("/stream_options/include_usage").asBoolean()).isTrue();
        assertThat(request.at("/messages/0/content").asText()).contains("只问该缺口", "evidenceAt", "深挖", "方向提示");
        String second = submit("second", "用 ConcurrentHashMap");
        assertThat(second).contains("event: score", "\"totalScore\":5.0", "\"supplementedAt\":1",
                "\"turn\":0", "\"turn\":1", "线程不安全", "用 ConcurrentHashMap");
        assertThat(first + second + output.getAll()).doesNotContain(marker);
        assertThat(used()).isEqualTo(720);
        assertThat(calls).hasValue(2);
    }
}
