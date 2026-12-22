package com.shibo.coach.ai;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeType;
import com.shibo.coach.ai.AiException.InvalidOutput;
import com.shibo.coach.ai.AiException.Issue;
import com.shibo.coach.config.AppProperties;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/** DeepSeek 流式评分客户端。 */
public class DeepSeekAiClient implements AiClient {
    static final int OUTPUT_LIMIT = 2048;
    private final String apiKey;
    private final AppProperties properties;
    private final PromptBuilder promptBuilder;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    DeepSeekAiClient(AppProperties properties, PromptBuilder promptBuilder, ObjectMapper objectMapper, String apiKey) {
        this.apiKey = apiKey;
        this.properties = properties;
        this.promptBuilder = promptBuilder;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(properties.ai().timeoutSeconds()))
                .build();
    }

    @Override
    public AiResult evaluate(AiRequest req, Consumer<String> tokenConsumer) {
        AppProperties.Ai ai = properties.ai();
        if (apiKey == null || apiKey.isBlank()) {
            throw new AiException("AI API key is not configured", null, 0, true);
        }
        // 请求一旦发出就可能计费，不在同一笔预算预留中再次发送。
        try {
            return requestAndParse(req, ai);
        } catch (IOException | IllegalArgumentException exception) {
            // 请求构造/序列化发生在发送前，未产生用量。
            throw new AiException("AI request could not be built", null, 0, true);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AiException("AI request interrupted", exception, -1, false);
        }
    }

    private AiResult requestAndParse(AiRequest req, AppProperties.Ai ai)
            throws IOException, InterruptedException {
        Map<String, Object> body = new HashMap<>();
        body.put("model", ai.model());
        body.put("messages", promptBuilder.build(req));
        body.put("stream", true);
        body.put("stream_options", Map.of("include_usage", true));
        body.put("max_tokens", OUTPUT_LIMIT);
        body.put("temperature", 0);
        body.put("enable_thinking", false);
        body.put("response_format", Map.of("type", "json_object"));

        URI endpoint = URI.create(trimSlash(ai.baseUrl()) + "/chat/completions");
        boolean localTest = "http".equals(endpoint.getScheme()) && "127.0.0.1".equals(endpoint.getHost());
        if (!"https".equalsIgnoreCase(endpoint.getScheme()) && !localTest
                || endpoint.getUserInfo() != null || endpoint.getQuery() != null || endpoint.getFragment() != null) {
            throw new AiException("Invalid AI endpoint", null, 0, true);
        }
        HttpRequest request = HttpRequest.newBuilder()
                .uri(endpoint)
                .timeout(Duration.ofSeconds(ai.timeoutSeconds()))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();

        // 限制整个响应的等待时间，包括已返回响应头但迟迟没有结束的流。
        var future = httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> response;
        try {
            response = future.get(ai.timeoutSeconds(), TimeUnit.SECONDS);
        } catch (TimeoutException exception) {
            future.cancel(true);
            throw new AiException.TimedOut(exception);
        } catch (ExecutionException exception) {
            if (exception.getCause() instanceof HttpTimeoutException cause) {
                throw new AiException.TimedOut(cause);
            }
            future.cancel(true);
            throw new AiException("AI request failed", exception, -1, false);
        } catch (InterruptedException exception) {
            future.cancel(true);
            throw exception;
        }
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            throw providerError(status, response.body());
        }

        StringBuilder content = new StringBuilder();
        int promptTokens = -1;
        int completionTokens = -1;
        boolean done = false;
        boolean truncated = false;
        for (String line : response.body().lines().toList()) {
            if (!line.startsWith("data:")) {
                continue;
            }
            String data = line.substring(5).trim();
            if ("[DONE]".equals(data)) {
                done = true;
                break;
            }
            JsonNode event;
            try {
                event = objectMapper.readTree(data);
            } catch (IOException exception) {
                throw new AiException("Invalid AI stream event");
            }
            if (event.hasNonNull("error")) throw providerError(200, data);
            JsonNode choices = event.path("choices");
            if (choices.isArray() && !choices.isEmpty()) {
                if ("length".equals(choices.get(0).path("finish_reason").asText())) truncated = true;
                JsonNode delta = choices.get(0).path("delta").path("content");
                if (delta.isTextual()) {
                    content.append(delta.asText());
                }
            }
            JsonNode usage = event.path("usage");
            if (usage.isObject()) {
                promptTokens = readUsage(usage.path("prompt_tokens"));
                completionTokens = readUsage(usage.path("completion_tokens"));
            }
        }

        long cost = promptTokens >= 0 && completionTokens >= 0 && (long) promptTokens + completionTokens > 0
                ? AiCost.micros(promptTokens, completionTokens) : -1;
        if (!done) throw new AiException("AI response stream ended without DONE", null, cost, false);
        try {
            if (truncated) throw new InvalidOutput(Issue.OUTPUT_TRUNCATED, "finish_reason");
            return parseResult(req, content.toString(), promptTokens, completionTokens);
        } catch (InvalidOutput exception) {
            throw exception.withCost(cost);
        }
    }

    private AiException providerError(int status, String body) {
        // 只保留固定分类。错误响应可能包含凭据片段，不能透传给调用方或日志。
        String code = "";
        try {
            var data = objectMapper.readTree(body);
            code = data.path("error").path("code").asText(data.path("code").asText(""));
        } catch (IOException ignored) {
            // 非 JSON 响应仍按状态码降级。
        }
        if (status == 402 || "Arrearage".equalsIgnoreCase(code) || "insufficient_quota".equalsIgnoreCase(code)) {
            return new AiException("AI account unavailable", null, 0, true, "INSUFFICIENT_BALANCE");
        }
        if (status == 401 || status == 403 || "InvalidApiKey".equalsIgnoreCase(code)) {
            return new AiException("AI access denied", null, 0, true, "ACCESS_DENIED");
        }
        return new AiException("AI service returned HTTP " + status, null,
                status == 400 || status == 429 ? 0 : -1, false);
    }

    private int readUsage(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToInt() && node.intValue() >= 0
                ? node.intValue() : -1;
    }

    private AiResult parseResult(AiRequest req, String content, int promptTokens, int completionTokens) {
        JsonNode result = parseResponse(content);
        if (result == null || !result.isObject()) throw new InvalidOutput(Issue.INVALID_TYPE, "root");

        // 深挖时只消费目标评分，不让模型重写的初答副本影响已确认的评分点。
        if (req.deepTarget() != null) {
            JsonNode grade = required(result, "deepGrade", "", JsonNodeType.OBJECT);
            int score = score(grade, "deepGrade.");
            String quote = evidence(grade, "deepGrade.", true);
            if (!req.currentAnswer().contains(quote)) {
                throw new InvalidOutput(Issue.EVIDENCE_MISMATCH, "deepGrade.evidence", quote.length());
            }
            return new AiResult(List.of(), 0, promptTokens, completionTokens, false, null,
                    null, null, new DeepGrade(score, quote));
        }

        JsonNode nodes = required(result, "criteria", "", JsonNodeType.ARRAY);
        Set<String> expected = new HashSet<>();
        req.activeCriteria().forEach(c -> expected.add(c.code()));
        var answers = new ArrayList<>(req.historyAnswers());
        answers.add(req.currentAnswer());
        List<CriterionScore> scores = new ArrayList<>();
        for (int i = 0; i < nodes.size(); i++) {
            JsonNode node = nodes.get(i);
            String path = "criteria[" + i + "].";
            if (!node.isObject()) throw new InvalidOutput(Issue.INVALID_TYPE, "criteria[" + i + "]");
            String code = required(node, "code", path, JsonNodeType.STRING).textValue();
            if (req.confirmedCodes().contains(code)) continue;
            if (!expected.remove(code)) throw new InvalidOutput(Issue.INVALID_CRITERIA, path + "code");
            int score = score(node, path);
            boolean missing = required(node, "missing", path, JsonNodeType.BOOLEAN).booleanValue();
            if (score == 5 && missing) throw new InvalidOutput(Issue.INVALID_SCORE, path + "missing");
            String quote = evidence(node, path, score > 0);
            Integer turn = source(answers, node.path("evidenceAt"), quote, path);
            scores.add(new CriterionScore(code, score, quote, missing, turn));
        }
        if (!expected.isEmpty()) throw new InvalidOutput(Issue.MISSING_FIELD, "criteria.code");
        var target = result.path("followupCode");
        var kind = switch (result.path("kind").asText()) {
            case "BASIC" -> QuestionKind.BASIC;
            case "MECHANISM" -> QuestionKind.MECHANISM;
            default -> null;
        };
        var candidate = result.path("probe");
        var probe = candidate.path("code").isTextual() && candidate.path("prompt").isTextual()
                ? new Probe(candidate.get("code").asText(), candidate.get("prompt").asText()) : null;
        return new AiResult(List.copyOf(scores), 0, promptTokens, completionTokens, false,
                target.isTextual() ? target.textValue() : null, kind, probe, null);
    }

    private static JsonNode required(JsonNode node, String name, String path, JsonNodeType type) {
        JsonNode value = node.path(name);
        if (value.isMissingNode() || value.isNull()) throw new InvalidOutput(Issue.MISSING_FIELD, path + name);
        if (value.getNodeType() != type) throw new InvalidOutput(Issue.INVALID_TYPE, path + name);
        return value;
    }

    private static int score(JsonNode node, String path) {
        var value = required(node, "score", path, JsonNodeType.NUMBER);
        if (!value.isIntegralNumber()) throw new InvalidOutput(Issue.INVALID_TYPE, path + "score");
        if (!value.canConvertToInt() || value.intValue() < 0 || value.intValue() > 5) {
            throw new InvalidOutput(Issue.INVALID_SCORE, path + "score");
        }
        return value.intValue();
    }

    private static String evidence(JsonNode node, String path, boolean nonEmpty) {
        String quote = required(node, "evidence", path, JsonNodeType.STRING).textValue().strip();
        if (nonEmpty && quote.isEmpty()) throw new InvalidOutput(Issue.MISSING_FIELD, path + "evidence", 0);
        if (quote.length() > 200) throw new InvalidOutput(Issue.EVIDENCE_TOO_LONG, path + "evidence", quote.length());
        return quote;
    }

    private static Integer source(List<String> answers, JsonNode source, String quote, String path) {
        if (quote.isEmpty()) return null;
        if (source.isInt()) {
            int index = source.intValue();
            if (index >= 0 && index < answers.size() && answers.get(index).contains(quote)) return index;
        } else if (!source.isMissingNode() && !source.isNull()) {
            throw new InvalidOutput(Issue.INVALID_TYPE, path + "evidenceAt");
        }
        // 仅在原文逐字匹配唯一一轮时纠正缺失或错位的序号，不猜测、不跨轮拼接。
        Integer match = null;
        for (int i = 0; i < answers.size(); i++) {
            if (!answers.get(i).contains(quote)) continue;
            if (match != null) throw new InvalidOutput(Issue.AMBIGUOUS_SOURCE, path + "evidenceAt", quote.length());
            match = i;
        }
        if (match == null) throw new InvalidOutput(Issue.EVIDENCE_MISMATCH, path + "evidence", quote.length());
        return match;
    }

    private JsonNode parseResponse(String response) {
        String json = response == null ? "" : response.trim();
        if (json.startsWith("```")) {
            int firstNewline = json.indexOf('\n');
            int lastFence = json.lastIndexOf("```");
            if (firstNewline < 0 || lastFence <= firstNewline) {
                throw new InvalidOutput(Issue.INVALID_JSON, "root");
            }
            json = json.substring(firstNewline + 1, lastFence).trim();
        }
        try {
            return objectMapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                            DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                    .readTree(json);
        } catch (IOException exception) {
            throw new InvalidOutput(Issue.INVALID_JSON, "root");
        }
    }

    private String trimSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
