package com.shibo.coach.ai;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** AI 评分客户端接口。 */
public interface AiClient {
    AiResult evaluate(AiRequest req, Consumer<String> tokenConsumer);

    record AiRequest(
            UUID sessionId,
            UUID sessionQuestionId,
            UUID interactionId,
            String questionPrompt,
            List<Criterion> criteria,
            List<String> historyAnswers,
            String currentAnswer,
            String referenceAnswer,
            String oralSummary,
            int maxScore) {
    }

    record Criterion(String code, String description, int weight, String ambiguityHint) {
    }

    record AiResult(
            List<CriterionScore> criteria,
            double totalScore,
            int promptTokens,
            int completionTokens,
            boolean mock) {
    }

    record CriterionScore(String code, int score, String evidence, boolean missing) {
    }
}
