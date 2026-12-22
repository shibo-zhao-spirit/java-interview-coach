package com.shibo.coach.ai;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.config.AppProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/** DeepSeek 流式评分客户端。 */
@Component
@ConditionalOnProperty(name = "app.mock-enabled", havingValue = "false")
public class DeepSeekAiClient implements AiClient {
    static final int OUTPUT_LIMIT = 2048;
    private final AppProperties properties;
    private final PromptBuilder promptBuilder;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public DeepSeekAiClient(AppProperties properties, PromptBuilder promptBuilder, ObjectMapper objectMapper) {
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
        if (ai.apiKey() == null || ai.apiKey().isBlank()) {
            throw new AiException("AI API key is not configured", null, 0, true);
        }
        // 请求一旦发出就可能计费，不在同一笔预算预留中再次发送。
        try {
            return requestAndParse(req, ai);
        } catch (IOException | IllegalArgumentException exception) {
            // 请求构造/序列化发生在发送前，未产生用量。
            throw new AiException("AI request could not be built", exception, 0, true);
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

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(trimSlash(ai.baseUrl()) + "/chat/completions"))
                .timeout(Duration.ofSeconds(ai.timeoutSeconds()))
                .header("Authorization", "Bearer " + ai.apiKey())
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
            boolean rejected = status == 400 || status == 401 || status == 402 || status == 403 || status == 429;
            boolean openImmediately = status == 401 || status == 402 || status == 403;
            throw new AiException("AI service returned HTTP " + status,
                    null, rejected ? 0 : -1, openImmediately);
        }

        StringBuilder content = new StringBuilder();
        int promptTokens = -1;
        int completionTokens = -1;
        boolean done = false;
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
                throw new AiException("Invalid AI stream event", exception, -1, false);
            }
            JsonNode choices = event.path("choices");
            if (choices.isArray() && !choices.isEmpty()) {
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

        long usage = promptTokens >= 0 && completionTokens >= 0 && (long) promptTokens + completionTokens > 0
                ? (long) promptTokens + completionTokens : -1;
        try {
            if (!done) {
                throw new AiException("AI response stream ended without DONE");
            }
            return parseResult(content.toString(), promptTokens, completionTokens);
        } catch (AiException exception) {
            throw new AiException(exception.getMessage(), exception, usage, false);
        }
    }

    private int readUsage(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToInt() && node.intValue() >= 0
                ? node.intValue() : -1;
    }

    private AiResult parseResult(String content, int promptTokens, int completionTokens) {
        JsonNode result = parseResponse(content);
        JsonNode criterionNodes = result.path("criteria");
        if (!criterionNodes.isArray()) {
            throw new AiException("AI response is missing criteria");
        }

        List<CriterionScore> scores = new ArrayList<>();
        for (JsonNode node : criterionNodes) {
            String code = node.path("code").asText(null);
            JsonNode scoreNode = node.path("score");
            if (!node.path("code").isTextual()) {
                throw new AiException("AI response criteria do not match the question");
            }
            if (!scoreNode.isIntegralNumber() || !scoreNode.canConvertToInt()) {
                throw new AiException("AI response contains an invalid score");
            }
            JsonNode evidenceNode = node.path("evidence");
            JsonNode missingNode = node.path("missing");
            if (!evidenceNode.isTextual() || !missingNode.isBoolean()) {
                throw new AiException("AI response contains an invalid criterion");
            }
            var source = node.path("evidenceAt");
            if (!source.isMissingNode() && !source.isNull() && !source.isInt()) {
                throw new AiException("Invalid evidence turn");
            }
            scores.add(new CriterionScore(code, scoreNode.intValue(), evidenceNode.asText(), missingNode.asBoolean(),
                    source.isInt() ? source.intValue() : null));
        }
        JsonNode target = result.path("followupCode");
        var kind = switch (result.path("kind").asText()) {
            case "BASIC" -> QuestionKind.BASIC;
            case "MECHANISM" -> QuestionKind.MECHANISM;
            default -> null;
        };
        var candidate = result.path("probe");
        var probe = candidate.path("code").isTextual() && candidate.path("prompt").isTextual()
                ? new Probe(candidate.get("code").asText(), candidate.get("prompt").asText()) : null;
        var grade = result.path("deepGrade");
        var deepGrade = grade.path("score").isInt() && grade.path("evidence").isTextual()
                ? new DeepGrade(grade.get("score").intValue(), grade.get("evidence").asText()) : null;
        return new AiResult(List.copyOf(scores), result.path("totalScore").asDouble(),
                promptTokens, completionTokens, false, target.isTextual() ? target.textValue() : null,
                kind, probe, deepGrade);
    }

    private JsonNode parseResponse(String response) {
        String json = response == null ? "" : response.trim();
        if (json.startsWith("```")) {
            int firstNewline = json.indexOf('\n');
            int lastFence = json.lastIndexOf("```");
            if (firstNewline < 0 || lastFence <= firstNewline) {
                throw new AiException("AI response has an invalid Markdown fence");
            }
            json = json.substring(firstNewline + 1, lastFence).trim();
        }
        try {
            return objectMapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                            DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                    .readTree(json);
        } catch (IOException exception) {
            throw new AiException("AI response is not valid JSON", exception, -1, false);
        }
    }

    private String trimSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
