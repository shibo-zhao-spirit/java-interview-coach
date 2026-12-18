package com.shibo.coach.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.config.AppProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** DeepSeek 流式评分客户端。 */
@Component
@ConditionalOnProperty(name = "app.mock-enabled", havingValue = "false")
public class DeepSeekAiClient implements AiClient {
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
            throw new AiException("AI API key is not configured");
        }

        int attempts = ai.maxRetries() + 1;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                return requestAndParse(req, tokenConsumer, ai);
            } catch (AiException exception) {
                if (!exception.retryable() || attempt == attempts) {
                    throw exception;
                }
            } catch (IOException exception) {
                if (attempt == attempts) {
                    throw new AiException("AI network request failed", exception, true);
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AiException("AI request interrupted", exception, false);
            }
        }
        throw new AiException("AI request failed", true);
    }

    private AiResult requestAndParse(AiRequest req, Consumer<String> tokenConsumer, AppProperties.Ai ai)
            throws IOException, InterruptedException {
        Map<String, Object> body = new HashMap<>();
        body.put("model", ai.model());
        body.put("messages", promptBuilder.build(req));
        body.put("stream", true);
        body.put("temperature", 0);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(trimSlash(ai.baseUrl()) + "/chat/completions"))
                .timeout(Duration.ofSeconds(ai.timeoutSeconds()))
                .header("Authorization", "Bearer " + ai.apiKey())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();

        HttpResponse<InputStream> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException exception) {
            throw exception;
        }

        int status = response.statusCode();
        if (status >= 500) {
            response.body().close();
            throw new AiException("AI service returned HTTP " + status, true);
        }
        if (status < 200 || status >= 300) {
            response.body().close();
            throw new AiException("AI service returned HTTP " + status, false);
        }

        StringBuilder content = new StringBuilder();
        int promptTokens = 0;
        int completionTokens = 0;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith("data:")) {
                    continue;
                }
                String data = line.substring(5).trim();
                if ("[DONE]".equals(data)) {
                    break;
                }
                JsonNode event;
                try {
                    event = objectMapper.readTree(data);
                } catch (IOException exception) {
                    throw new AiException("Invalid AI stream event", exception, false);
                }
                JsonNode choices = event.path("choices");
                if (choices.isArray() && !choices.isEmpty()) {
                    JsonNode delta = choices.get(0).path("delta").path("content");
                    if (delta.isTextual()) {
                        String token = delta.asText();
                        content.append(token);
                        if (tokenConsumer != null) {
                            tokenConsumer.accept(token);
                        }
                    }
                }
                JsonNode usage = event.path("usage");
                if (usage.isObject()) {
                    promptTokens = usage.path("prompt_tokens").asInt(promptTokens);
                    completionTokens = usage.path("completion_tokens").asInt(completionTokens);
                }
            }
        } catch (IOException exception) {
            throw new AiException("Failed to read AI response", exception, true);
        }

        JsonNode result = parseResponse(content.toString());
        JsonNode criterionNodes = result.path("criteria");
        if (!criterionNodes.isArray()) {
            throw new AiException("AI response is missing criteria", false);
        }

        Map<String, AiClient.Criterion> requested = new HashMap<>();
        for (AiClient.Criterion criterion : req.criteria()) {
            requested.put(criterion.code(), criterion);
        }
        Set<String> expectedCodes = requested.keySet();
        Set<String> receivedCodes = new HashSet<>();
        List<CriterionScore> scores = new ArrayList<>();
        for (JsonNode node : criterionNodes) {
            String code = node.path("code").asText(null);
            JsonNode scoreNode = node.path("score");
            if (code == null || !requested.containsKey(code) || !receivedCodes.add(code)) {
                throw new AiException("AI response criteria do not match the question", false);
            }
            if (!scoreNode.isIntegralNumber() || scoreNode.intValue() < 0 || scoreNode.intValue() > 5) {
                throw new AiException("AI response contains an invalid score", false);
            }
            JsonNode evidenceNode = node.path("evidence");
            JsonNode missingNode = node.path("missing");
            if (!evidenceNode.isTextual() || !missingNode.isBoolean()) {
                throw new AiException("AI response contains an invalid criterion", false);
            }
            scores.add(new CriterionScore(code, scoreNode.intValue(), evidenceNode.asText(), missingNode.asBoolean()));
        }
        if (!receivedCodes.equals(expectedCodes)) {
            throw new AiException("AI response criteria do not match the question", false);
        }

        double totalScore = req.criteria().stream()
                .mapToDouble(criterion -> criterion.weight()
                        * scores.stream()
                        .filter(score -> score.code().equals(criterion.code()))
                        .findFirst().orElseThrow().score() / 5.0)
                .sum();
        return new AiResult(List.copyOf(scores), totalScore, promptTokens, completionTokens, false);
    }

    private JsonNode parseResponse(String response) {
        String json = response == null ? "" : response.trim();
        if (json.startsWith("```")) {
            int firstNewline = json.indexOf('\n');
            int lastFence = json.lastIndexOf("```");
            if (firstNewline < 0 || lastFence <= firstNewline) {
                throw new AiException("AI response has an invalid Markdown fence", false);
            }
            json = json.substring(firstNewline + 1, lastFence).trim();
        }
        try {
            return objectMapper.readTree(json);
        } catch (IOException exception) {
            throw new AiException("AI response is not valid JSON", exception, false);
        }
    }

    private String trimSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
