package com.shibo.coach.ai;

import com.shibo.coach.auth.TestMailbox;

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
import org.junit.jupiter.params.provider.ValueSource;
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
    @Autowired TestMailbox mailbox;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @MockitoBean AiClient client;
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicReference<JsonNode> payload = new AtomicReference<>();
    private final String marker = "test-" + UUID.randomUUID();
    private HttpServer stub;
    private String question;
    private Cookie cookie;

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
        cookie = response.getCookie("guest_token");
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
        var pending = mvc.perform(post(question + "/answers").cookie(cookie)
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
        assertThat(output.getAll()).contains(status == 200 ? "stage=OUTPUT_VALIDATION reason=INVALID_JSON field=root"
                : status == 0 ? "stage=UPSTREAM reason=AI_TIMEOUT" : "stage=UPSTREAM reason=UPSTREAM_ERROR");
    }

    @Test
    void missingScoreRetriesOnlyOnceAndReplaysWithoutChargingAgain(CapturedOutput output) throws Exception {
        respond(200, "", """
                {"kind":"BASIC","criteria":[{"code":"safety","missing":false,"evidence":"使用并发集合"}]}
                """, """
                {"criteria":[{"code":"safety","score":4,"missing":false,"evidence":"使用并发集合","evidenceAt":0}]}
                """);
        String scored = submit("half", "使用并发集合");
        assertThat(scored).contains("event: score", "\"totalScore\":4.0").doesNotContain("event: degraded");
        assertThat(submit("half", "使用并发集合")).contains("event: score");
        assertThat(payload.get().at("/messages/0/content").asText()).contains("补评", "score 必填", "80字");
        assertThat(used()).isEqualTo(720);
        assertThat(calls).hasValue(2);
        assertThat(output.getAll()).contains("SCORE_RETRY").doesNotContain(marker, "使用并发集合");
    }

    @ParameterizedTest
    @CsvSource({"208,true", "120,false"})
    void imperfectQuoteRetainsProviderScore(int length, boolean matches, CapturedOutput output) throws Exception {
        String quote = "答".repeat(length);
        respond(200, "", """
                {"kind":"BASIC","criteria":[{"code":"safety","score":4,"missing":false,"evidence":"%s","evidenceAt":0}]}
                """.formatted(quote));
        String scored = submit("initial", matches ? quote : "错误示例");
        assertThat(scored).contains("event: score", "\"score\":4", "\"totalScore\":4.0")
                .doesNotContain(quote, "event: degraded");
        if (matches) assertThat(scored).contains("\"evidence\":\"" + "答".repeat(80) + "\"");
        else assertThat(scored).contains("\"evidence\":\"\"", "\"evidenceAt\":null", "\"sources\":[]");
        assertThat(output.getAll()).contains(matches ? "EVIDENCE_TRUNCATED" : "EVIDENCE_CLEARED")
                .doesNotContain(quote, marker);
        assertThat(calls).hasValue(1);
        assertThat(used()).isEqualTo(360);
    }

    @ParameterizedTest
    @CsvSource({
            "null,MISSING_FIELD,deepGrade,-1",
            "'{\"score\":\"4\",\"evidence\":\"ok\"}',INVALID_TYPE,deepGrade.score,-1",
            "'{\"score\":6,\"evidence\":\"ok\"}',INVALID_SCORE,deepGrade.score,-1"
    })
    void invalidDepthFailsOnceWithRedactedField(String grade, String reason, String field, int length,
                                                CapturedOutput output) throws Exception {
        String answer = "独立作答标记" + "甲".repeat(201);
        respond(200, "", """
                {"kind":"MECHANISM","criteria":[{"code":"safety","score":5,"missing":false,
                 "evidence":"线程不安全，改用 ConcurrentHashMap","evidenceAt":0}]}
                """, "{\"private\":\"独立响应标记\",\"deepGrade\":" + grade + "}");
        assertThat(submit("first", "线程不安全，改用 ConcurrentHashMap")).contains("event: followup");
        String stream = submit("second", answer);
        assertThat(stream).contains("event: degraded", "参考答案").doesNotContain("event: score", field);
        assertThat(submit("second", answer)).contains("event: degraded");
        assertThat(used()).isEqualTo(720);
        assertThat(calls).hasValue(2);
        assertThat(output.getAll()).contains("turn=1 stage=OUTPUT_VALIDATION reason=" + reason
                        + " field=" + field + " length=" + length)
                .doesNotContain(marker, "独立作答标记", "独立响应标记", "线程不安全");
    }

    private JsonNode newMemberRound() throws Exception {
        String category = UUID.randomUUID().toString();
        for (int i = 0; i < 5; i++) {
            UUID id = UUID.randomUUID();
            db.update("""
                    INSERT INTO questions(id,code,category,title,prompt,reference_answer,oral_summary,visibility,content_hash)
                    VALUES (?, ?, ?, '集合', ?, '参考答案', '口述示例', 'public', 'fixture')
                    """, id, id.toString(), category, "HashMap 的桶定位与冲突 " + i);
            db.update("""
                    INSERT INTO question_criteria(id,question_id,code,description,weight,ambiguity_hint,sort_order)
                    VALUES (?, ?, 'bucket', '桶定位', 3, '未说明定位', 0),
                           (?, ?, 'collision', '解决冲突', 2, '未说明存储', 1)
                    """, UUID.randomUUID(), id, UUID.randomUUID(), id);
        }
        String credentials = json.writeValueAsString(Map.of("email", category + "@example.test", "password", "test-pass-123"));
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(mailbox.registration(mvc, category + "@example.test", "test-pass-123")))
                .andExpect(status().isCreated());
        cookie = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(credentials))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie("coach_session");
        var view = json.readTree(mvc.perform(post("/api/v1/sessions").cookie(cookie).header("Idempotency-Key", category)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("category", category))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsByteArray());
        return view;
    }

    @Test
    void partialWrongUnknownAndRecoveredScoresAllSettleInOneMemberRound(CapturedOutput output) throws Exception {
        var view = newMemberRound();
        String url = "/api/v1/sessions/" + view.path("id").asText();
        String bucket = """
                {"code":"bucket","score":5,"missing":false,"evidence":"哈希定位"}""";
        String chain = """
                {"code":"collision","score":5,"missing":false,"evidence":"链表"}""";
        String missed = """
                {"code":"collision","score":0,"missing":true,"evidence":""}""";
        String unknown = """
                {"code":"bucket","score":0,"missing":true,"evidence":""}""";
        String wrong = unknown.replace("\"evidence\":\"\"", "\"evidence\":\"随机定位\"");
        String basic = "{\"kind\":\"BASIC\",\"criteria\":[";
        String longQuote = "甲".repeat(208);
        String fabricated = "乙".repeat(120);
        respond(200, "",
                basic + bucket + "," + missed + "]}",
                basic + chain.replace("链表", "链，表") + "]}",
                basic + wrong + "," + missed + "]}",
                basic + unknown + "," + missed + "]}",
                basic + unknown + "," + missed + "]}",
                basic + unknown + "," + missed + "]}",
                basic + bucket.replace("\"score\":5,", "") + "," + chain + "]}",
                basic + bucket + "," + missed + "]}",
                basic + bucket.replace("哈希定位", longQuote) + "," + chain.replace("链表", fabricated) + "]}");
        String[][] answers = {{"哈希定位", "使用链 表"}, {"随机定位", "仍然认为随机"},
                {"不知道", "还是不会"}, {"哈希定位，链表"}, {longQuote}};
        for (int i = 0; i < answers.length; i++) {
            question = url + "/questions/" + view.at("/currentQuestion/id").asText();
            for (int turn = 0; turn < answers[i].length; turn++) {
                var stream = submit("sample-" + i + "-" + turn, answers[i][turn]);
                assertThat(stream).contains(turn + 1 < answers[i].length ? "event: followup" : "event: score")
                        .doesNotContain("event: degraded");
            }
            if (i == 3) assertThat(payload.get().at("/messages/0/content").asText())
                    .contains("补评", "\"code\":\"bucket\"").doesNotContain("\"code\":\"collision\"");
            view = json.readTree(mvc.perform(post(question + "/next").cookie(cookie)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsByteArray());
        }
        var report = json.readTree(mvc.perform(get(url + "/report").cookie(cookie)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
        assertThat(report.path("scoreStatus").asText()).isEqualTo("SCORED");
        assertThat(report.path("totalScore").asDouble()).isEqualTo(14.2);
        var rows = report.path("questions");
        assertThat(rows).hasSize(5);
        for (JsonNode row : rows) assertThat(row.at("/result/scoreStatus").asText()).isEqualTo("SCORED");
        assertThat(rows.at("/0/result/score/1/evidence").asText()).isEqualTo("链 表");
        assertThat(rows.at("/0/result/score/1/evidenceAt").asInt()).isOne();
        assertThat(rows.at("/1/result/totalScore").asDouble(-1)).isZero();
        assertThat(rows.at("/2/result/totalScore").asDouble(-1)).isZero();
        assertThat(rows.at("/3/result/score/1/score").asInt()).isEqualTo(5);
        assertThat(rows.at("/4/result/score/0/evidence").asText()).isEqualTo("甲".repeat(80));
        assertThat(rows.at("/4/result/score/1/evidence").asText()).isEmpty();
        assertThat(rows.at("/4/result/score/1/score").asInt()).isEqualTo(4);
        assertThat(calls).hasValue(9);
        assertThat(used()).isEqualTo(9 * 360);
        assertThat(output.getAll()).contains("SCORE_REPAIRED", "EVIDENCE_NORMALIZED", "EVIDENCE_TRUNCATED",
                "EVIDENCE_CLEARED").doesNotContain(marker, longQuote, fabricated, "答题处理失败");
    }

    @ParameterizedTest
    @ValueSource(strings = {"invalid", "{\"criteria\":[{\"code\":\"bucket\",\"score\":null}]}"})
    void failedRepairKeepsOtherPointsAndExcludesOnlyUnscoredWeight(String retry) throws Exception {
        var view = newMemberRound();
        String url = "/api/v1/sessions/" + view.path("id").asText();
        question = url + "/questions/" + view.at("/currentQuestion/id").asText();
        respond(200, "", """
                {"kind":"BASIC","criteria":[{"code":"bucket","missing":false},
                 {"code":"collision","score":4,"missing":false,"evidence":"链表"}]}
                """, retry);
        for (int i = 0; i < 2; i++) {
            assertThat(submit("same", "链表")).contains("event: score", "\"score\":null", "\"totalScore\":1.6",
                    "\"maxScore\":2", "\"score\":4").doesNotContain("event: degraded");
        }
        var state = json.readTree(mvc.perform(get(url).cookie(cookie)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
        assertThat(state.at("/currentQuestion/result/maxScore").asDouble()).isEqualTo(2);
        assertThat(calls).hasValue(2);
        assertThat(used()).isEqualTo(720);
    }

    @Test
    void explicitUnansweredAfterFailedRepairIsZeroNotAFabricatedPositiveGrade() throws Exception {
        String unanswered = """
                {"kind":"MECHANISM","criteria":[{"code":"safety","missing":true,"evidence":"","evidenceAt":null}]}
                """;
        respond(200, "", unanswered, unanswered, unanswered, unanswered);
        assertThat(submit("first", "这里说的是别的话题")).contains("event: followup");
        assertThat(submit("second", "答不出来")).contains("event: score", "\"totalScore\":0.0")
                .doesNotContain("event: degraded");
        assertThat(calls).hasValue(4);
    }

    @Test
    void missingDeepScoreRetriesOnceAndKeepsConfirmedScoreIfRetryAlsoOmitsIt() throws Exception {
        respond(200, "", """
                {"kind":"MECHANISM","criteria":[{"code":"safety","score":5,"missing":false,
                 "evidence":"线程不安全，改用 ConcurrentHashMap","evidenceAt":0}]}
                """, "{\"deepGrade\":{\"evidence\":\"竞争\"}}", "{\"deepGrade\":{\"score\":null}}");
        assertThat(submit("first", "线程不安全，改用 ConcurrentHashMap")).contains("event: followup");
        assertThat(submit("second", "存在竞争")).contains("event: score", "\"totalScore\":5.0",
                "线程不安全，改用 ConcurrentHashMap").doesNotContain("event: degraded");
        assertThat(calls).hasValue(3);
        assertThat(used()).isEqualTo(1080);
    }

    @Test
    void explicitConceptErrorSurvivesRepairAndCorrection() throws Exception {
        respond(200, "", """
                {"kind":"BASIC","criteria":[{"code":"safety","missing":true,"conceptError":true}]}
                """, """
                {"criteria":[{"code":"safety","score":1,"missing":true,"evidence":"线程安全"}]}
                """, """
                {"criteria":[{"code":"safety","score":5,"missing":false,"conceptError":false,
                              "evidence":"非线程安全，改用 ConcurrentHashMap","evidenceAt":1}]}
                """);
        assertThat(submit("wrong", "线程安全")).contains("event: followup").doesNotContain("提示：");
        assertThat(payload.get().at("/messages/0/content").asText()).contains("conceptError", "补评");
        assertThat(submit("fixed", "非线程安全，改用 ConcurrentHashMap")).contains("event: score",
                "\"initialScore\":1", "\"conceptError\":true", "\"score\":4", "\"totalScore\":4.0");
        assertThat(calls).hasValue(3);
    }

    @Test
    void deepGradeKeepsScoreEvenWhenQuoteCannotBeVerified() throws Exception {
        respond(200, "", """
                {"kind":"MECHANISM","criteria":[{"code":"safety","score":5,"missing":false,
                 "evidence":"线程不安全，改用 ConcurrentHashMap","evidenceAt":0}]}
                """, """
                {"deepGrade":{"score":5,"evidence":"改写过的追答"}}
                """);
        assertThat(submit("first", "线程不安全，改用 ConcurrentHashMap")).contains("event: followup");
        assertThat(submit("second", "并发写入存在竞争")).contains("event: score", "\"totalScore\":4.0",
                "线程不安全，改用 ConcurrentHashMap").doesNotContain("改写过的追答");
        assertThat(calls).hasValue(2);
    }

    @Test
    void memberRoundScoresFourFollowupsAndOneDirectAnswer(CapturedOutput output) throws Exception {
        var view = newMemberRound();
        String url = "/api/v1/sessions/" + view.path("id").asText();

        String located = """
                {"code":"bucket","score":5,"evidence":"哈希定位","evidenceAt":0,"missing":false}""";
        String resolved = """
                {"code":"collision","score":5,"evidence":"链表","evidenceAt":0,"missing":false}""";
        String missing = """
                {"code":"collision","score":0,"evidence":"","missing":true}""";
        String empty = """
                {"code":"bucket","score":0,"evidence":"","missing":true}""";
        String both = located + "," + resolved;
        String mechanism = "{\"kind\":\"MECHANISM\",\"criteria\":[";
        String basic = "{\"kind\":\"BASIC\",\"criteria\":[";
        respond(200, "",
                // 补漏：旧点副本类型错误，新点的来源序号错位。
                mechanism + located + "," + missing + "]}",
                mechanism + "{\"code\":\"bucket\",\"score\":false}," + resolved + "]}",
                // 深挖：只返回本轮深挖分数。
                mechanism + both + "],\"probe\":{\"code\":\"bucket\",\"prompt\":\"桶定位为何可以用位运算？\"}}",
                "{\"deepGrade\":{\"score\":4,\"evidence\":\"容量是二的幂\"}}",
                // 连续两次补漏：第二次不重复返回第一轮已补齐的点。
                mechanism + empty + "," + missing + "],\"followupCode\":\"bucket\"}",
                mechanism + located + "," + missing + "]}",
                mechanism + resolved.replace(",\"evidenceAt\":0", "") + "]}",
                // 基础题提示后答出，以及直接答对。
                basic + empty + "," + missing + "]}",
                basic + both + "]}",
                basic + both + "]}");
        String full = "用哈希定位，冲突时用链表";
        String[][] answers = {{"哈希定位", "用链表"}, {full, "因为容量是二的幂"},
                {"不会", "哈希定位", "链表"}, {"不知道", full}, {full}};
        for (int i = 0; i < answers.length; i++) {
            question = url + "/questions/" + view.at("/currentQuestion/id").asText();
            for (int turn = 0; turn < answers[i].length; turn++) {
                String event = submit("question-" + i + "-" + turn, answers[i][turn]);
                assertThat(event).contains(turn == answers[i].length - 1 ? "event: score" : "event: followup")
                        .doesNotContain("event: degraded");
                if (i == 1 && turn == 1) {
                    assertThat(payload.get().at("/messages/0/content").asText())
                            .contains("\"deepGrade\":{", "\"deepTarget\":\"bucket\"").doesNotContain("\"deepGrade\":null");
                }
                if (i == 2 && turn == 2) {
                    assertThat(payload.get().at("/messages/0/content").asText())
                            .contains("\"evidenceAt\":2", "\"code\":\"collision\"").doesNotContain("\"code\":\"bucket\"");
                }
            }
            view = json.readTree(mvc.perform(post(question + "/next").cookie(cookie))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        }
        var report = json.readTree(mvc.perform(get(url + "/report").cookie(cookie))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        assertThat(report.path("scoreStatus").asText()).isEqualTo("SCORED");
        var rows = report.path("questions");
        assertThat(rows).hasSize(5);
        for (int i = 0; i < 5; i++) {
            assertThat(rows.get(i).path("followUpCount").asInt(-1)).isEqualTo(answers[i].length - 1);
            assertThat(rows.get(i).at("/result/scoreStatus").asText()).isEqualTo("SCORED");
        }
        assertThat(rows.at("/0/result/score/0/evidence").asText()).isEqualTo("哈希定位");
        assertThat(rows.at("/0/result/score/1/supplementedAt").asInt()).isOne();
        assertThat(rows.at("/1/result/score/0/deepEvidence").asText()).isEqualTo("容量是二的幂");
        assertThat(rows.at("/1/result/totalScore").asDouble()).isEqualTo(4.4);
        assertThat(rows.at("/2/result/score/0/supplementedAt").asInt()).isOne();
        assertThat(rows.at("/2/result/score/1/supplementedAt").asInt()).isEqualTo(2);
        assertThat(rows.at("/3/result/totalScore").asDouble()).isEqualTo(3);
        assertThat(rows.at("/4/result/totalScore").asDouble()).isEqualTo(5);
        assertThat(calls).hasValue(10);
        assertThat(used()).isEqualTo(3600);
        assertThat(output.getAll()).doesNotContain("答题处理失败", marker);
    }

    @Test
    void depthOnlyNeedsCurrentGradeEvenWhenProviderRewritesConfirmedEvidence() throws Exception {
        respond(200, "", """
                {"kind":"MECHANISM","criteria":[{"code":"safety","score":5,"missing":false,
                 "evidence":"线程不安全，改用 ConcurrentHashMap","evidenceAt":0}]}
                """, """
                {"criteria":[{"code":"safety","score":5,"missing":false,"evidence":"改写过的初答","evidenceAt":1}],
                 "deepGrade":{"score":4,"evidence":"并发写入存在竞争"}}
                """);
        assertThat(submit("first", "线程不安全，改用 ConcurrentHashMap")).contains("event: followup");
        String second = submit("second", "并发写入存在竞争");
        assertThat(second).contains("event: score", "\"totalScore\":4.0", "线程不安全，改用 ConcurrentHashMap",
                "\"deepEvidence\":\"并发写入存在竞争\"").doesNotContain("改写过的初答");
        assertThat(calls).hasValue(2);
        assertThat(used()).isEqualTo(720);
    }

    @Test
    void partialCoverageGetsOneTargetedQuestionAndBothSourcesAreRetained(CapturedOutput output) throws Exception {
        respond(200, "", """
                {"kind":"MECHANISM","criteria":[{"code":"safety","score":3,"evidence":"线程不安全",
                "evidenceAt":0,"missing":true}],"followupCode":"safety",
                "probe":{"code":"safety","prompt":"并发时会选什么 HashMap 替代方案？"}}
                """, """
                {"kind":"MECHANISM","criteria":[{"code":"safety","score":5,"evidence":"用 ConcurrentHashMap",
                "evidenceAt":0,"missing":false}]}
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
        assertThat(second).contains("event: score", "\"totalScore\":4.0", "\"supplementedAt\":1",
                "\"turn\":0", "\"turn\":1", "线程不安全", "用 ConcurrentHashMap");
        assertThat(first + second + output.getAll()).doesNotContain(marker);
        assertThat(used()).isEqualTo(720);
        assertThat(calls).hasValue(2);
    }
}
