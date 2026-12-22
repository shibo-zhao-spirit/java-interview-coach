package com.shibo.coach.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.config.AppProperties;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 仅在回环地址模拟提供商返回的流，验证真实适配器和输出边界。 */
class DeepSeekAiClientTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AiClient.AiRequest request = new AiClient.AiRequest(null, null, null, "原题",
            List.of(new AiClient.Criterion("a", "要点", 5, "提示")),
            List.of(), List.of(), "不知道", "参考答案", "示例", 5);
    private HttpServer provider;
    private DeepSeekAiClient client;

    @BeforeEach
    void start() throws IOException {
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.start();
        client = newClient(3);
    }

    private DeepSeekAiClient newClient(int timeoutSeconds) {
        var endpoint = "http://127.0.0.1:" + provider.getAddress().getPort();
        var properties = new AppProperties("Asia/Shanghai", 3, 1, 5, 5, "", 7, false,
                new AppProperties.Ai(endpoint, "fixture", timeoutSeconds, "1"));
        return new DeepSeekAiClient(properties, new PromptBuilder(json), json, "fixture-only");
    }

    @AfterEach
    void stop() {
        provider.stop(0);
    }

    @Test
    void modesDependOnKeyAloneAndSecretsStayOutOfPrintableSettings() {
        var props = new AppProperties("Asia/Shanghai", 3, 1, 5, 5, "", 7, false, null);
        var prompts = new PromptBuilder(json);
        for (var key : new String[]{null, "", "  "}) {
            assertThat(AiConfiguration.create(key, props, prompts, json).mockEnabled()).isTrue();
        }
        var real = AiConfiguration.create("fixture-only", props, prompts, json);
        assertThat(real.mockEnabled()).isFalse();
        assertThat(real.toString() + props).doesNotContain("fixture-only");
    }

    @Test
    void structuredResponseIsParsedWithoutLeakingRawTokens() {
        respond("""
                {"criteria":[{"code":"a","score":0,"missing":true,"evidence":""}],
                "followupCode":"a","prompt":"换一题","totalScore":999}
                """);
        var tokens = new ArrayList<String>();
        var result = client.evaluate(request, tokens::add);
        assertThat(result.followupCode()).isEqualTo("a");
        assertThat(result.promptTokens()).isEqualTo(20);
        assertThat(result.completionTokens()).isEqualTo(10);
        assertThat(result.criteria()).containsExactly(new AiClient.CriterionScore("a", 0, "", true));
        assertThat(tokens).isEmpty();
    }

    @Test
    void parsesGeneratedProbeAndTurnSpecificEvidence() {
        respond("""
                {"kind":"MECHANISM","criteria":[{"code":"a","score":5,"missing":false,"evidence":"不知道","evidenceAt":0}],
                "probe":{"code":"a","prompt":"缓存更新失败后如何恢复？"},"deepGrade":{"score":4,"evidence":"补充原话"}}
                """);
        var result = client.evaluate(request, null);
        assertThat(result.kind()).isEqualTo(AiClient.QuestionKind.MECHANISM);
        assertThat(result.probe()).isEqualTo(new AiClient.Probe("a", "缓存更新失败后如何恢复？"));
        assertThat(result.criteria().getFirst().evidenceAt()).isZero();
        assertThat(result.deepGrade()).isNull(); // 初答不采纳额外返回的深挖分数。
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "malformed", "{\"criteria\":[]} {}",
            "{\"criteria\":[],\"criteria\":[]}",
            "{\"criteria\":[{\"code\":\"a\",\"score\":4.5,\"missing\":false,\"evidence\":\"x\"}]}",
            "{\"criteria\":[{\"code\":\"a\",\"score\":4294967296,\"missing\":true,\"evidence\":\"\"}]}"
    })
    void invalidPayloadFailsClosed(String data) {
        respond(data);
        assertThatThrownBy(() -> client.evaluate(request, null)).isInstanceOf(AiException.class);
    }

    @Test
    void ambiguousEvidenceWithoutSourceNeverGetsAssignedToTheLatestTurn() {
        var followup = new AiClient.AiRequest(null, null, null, "原题", request.criteria(),
                List.of("哈希定位"), List.of("如何解决冲突？"), "哈希定位，冲突使用链表", "", "", 5);
        respond("""
                {"criteria":[{"code":"a","score":5,"missing":false,"evidence":"哈希定位"}]}
                """);
        var point = client.evaluate(followup, null).criteria().getFirst();
        assertThat(point.evidence()).isEmpty();
        assertThat(point.evidenceAt()).isNull();
        assertThat(point.score()).isEqualTo(5);
    }

    @Test
    void truncatedOutputIsIdentifiableEvenWithPartialJson() {
        respond("{", "length");
        assertThatThrownBy(() -> client.evaluate(request, null))
                .isInstanceOfSatisfying(AiException.InvalidOutput.class, error -> {
                    assertThat(error.issue()).isEqualTo(AiException.Issue.OUTPUT_TRUNCATED);
                    assertThat(error.costMicros()).isEqualTo(120);
                });
    }

    @Test
    void incompatibleEvidenceIsClearedWithoutLosingTheScore() {
        respond("""
                {"criteria":[{"code":"a","score":5,"missing":false,"evidenceAt":0,"evidence":"页面上不存在的文字"}]}
                """);
        var point = client.evaluate(request, null).criteria().getFirst();
        assertThat(point.evidenceUnavailable()).isTrue();
        assertThat(point.evidence()).isEmpty();
        assertThat(point.score()).isEqualTo(5);
    }

    @Test
    void normalizedMatchReturnsOnlyTheExactSubstringOfTheFollowup() {
        var followup = new AiClient.AiRequest(null, null, null, "原题", request.criteria(),
                List.of("哈希定位"), List.of("如何解决冲突？"), "发生冲突时，使用 链表；或\n红黑树。", "", "", 5);
        respond("""
                {"criteria":[{"code":"a","score":4,"missing":false,"evidenceAt":0,"evidence":"使用链表，或红黑树"}]}
                """);
        var point = client.evaluate(followup, null).criteria().getFirst();
        assertThat(point.evidence()).isEqualTo("使用 链表；或\n红黑树");
        assertThat(point.evidenceAt()).isOne();
        assertThat(point.evidenceUnavailable()).isFalse();
    }

    @Test
    void truncationCannotSplitSupplementaryCharacters() {
        String quote = "字".repeat(79) + "𠀀".repeat(50);
        var longAnswer = new AiClient.AiRequest(null, null, null, "原题", request.criteria(),
                List.of(), List.of(), quote, "", "", 5);
        respond("""
                {"criteria":[{"code":"a","score":4,"missing":false,"evidenceAt":0,"evidence":"%s"}]}
                """.formatted(quote));
        assertThat(client.evaluate(longAnswer, null).criteria().getFirst().evidence())
                .isEqualTo("字".repeat(79) + "𠀀");
    }

    @Test
    void matchingPrefixDoesNotValidateAnInventedSuffix() {
        String quote = "字".repeat(208);
        var longAnswer = new AiClient.AiRequest(null, null, null, "原题", request.criteria(),
                List.of(), List.of(), quote, "", "", 5);
        respond("""
                {"criteria":[{"code":"a","score":4,"missing":false,"evidenceAt":0,"evidence":"%s伪造后缀"}]}
                """.formatted(quote));
        assertThat(client.evaluate(longAnswer, null).criteria().getFirst().evidence()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {402, 429, 503})
    void doesNotRetryAProviderRequest(int status) {
        var requests = new java.util.concurrent.atomic.AtomicInteger();
        provider.createContext("/chat/completions", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(status, -1);
            }
        });
        assertThatThrownBy(() -> client.evaluate(request, null))
                .isInstanceOfSatisfying(AiException.class, error -> {
                    assertThat(error.costMicros()).isEqualTo(status < 500 ? 0 : -1);
                    assertThat(error.openImmediately()).isEqualTo(status == 402);
                });
        assertThat(requests).hasValue(1);
    }

    @Test
    void acceptedThenTimedOutRequestHasUncertainUsageAndIsOnlySentOnce() {
        var requests = new java.util.concurrent.atomic.AtomicInteger();
        provider.createContext("/chat/completions", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(200, 0);
                try {
                    Thread.sleep(1800);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        var quick = newClient(1);
        assertThatThrownBy(() -> quick.evaluate(request, null))
                .isInstanceOfSatisfying(AiException.TimedOut.class, error -> assertThat(error.costMicros()).isEqualTo(-1));
        assertThat(requests).hasValue(1);
    }

    private void respond(String output) {
        respond(output, "stop");
    }

    private void respond(String output, String finishReason) {
        provider.createContext("/chat/completions", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                int cut = output.length() / 2;
                StringBuilder response = new StringBuilder();
                for (String fragment : List.of(output.substring(0, cut), output.substring(cut))) {
                    var chunk = Map.of("choices", List.of(Map.of("delta", Map.of("content", fragment))));
                    response.append("data: ").append(json.writeValueAsString(chunk)).append("\n\n");
                }
                response.append("data: {\"choices\":[{\"finish_reason\":\"").append(finishReason).append("\"}]}\n\n");
                response.append("data: {\"usage\":{\"prompt_tokens\":20,\"completion_tokens\":10}}\n\n")
                        .append("data: [DONE]\n\n");
                byte[] bytes = response.toString().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream; charset=utf-8");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
    }
}
