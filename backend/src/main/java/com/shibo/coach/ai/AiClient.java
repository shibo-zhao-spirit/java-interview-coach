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
            List<String> followupPrompts,
            String currentAnswer,
            String referenceAnswer,
            String oralSummary,
            int maxScore) {
    }

    record Criterion(String code, String description, int weight, String ambiguityHint) {
    }

    /** followupCode 是候选要点，不能包含任意追问文本。总分字段不参与结算。 */
    record AiResult(
            List<CriterionScore> criteria,
            double totalScore,
            int promptTokens,
            int completionTokens,
            boolean mock,
            String followupCode) {
    }

    record CriterionScore(String code, int score, String evidence, boolean missing) {
    }
}
