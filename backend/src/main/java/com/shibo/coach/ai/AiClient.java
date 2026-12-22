package com.shibo.coach.ai;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** AI 评分客户端接口。 */
public interface AiClient {
    default boolean mockEnabled() { return false; }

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
            int maxScore,
            String deepTarget,
            Set<String> confirmedCodes) {
        /** 初答已确认的分数及证据保留在服务端，模型只需处理剩余要点或深挖目标。 */
        public List<Criterion> activeCriteria() {
            return criteria.stream().filter(c -> deepTarget == null
                    ? !confirmedCodes.contains(c.code()) : deepTarget.equals(c.code())).toList();
        }

        public AiRequest(UUID sessionId, UUID sessionQuestionId, UUID interactionId,
                         String questionPrompt, List<Criterion> criteria, List<String> historyAnswers,
                         List<String> followupPrompts, String currentAnswer, String referenceAnswer,
                         String oralSummary, int maxScore, String deepTarget) {
            this(sessionId, sessionQuestionId, interactionId, questionPrompt, criteria, historyAnswers,
                    followupPrompts, currentAnswer, referenceAnswer, oralSummary, maxScore, deepTarget, Set.of());
        }

        public AiRequest(UUID sessionId, UUID sessionQuestionId, UUID interactionId,
                         String questionPrompt, List<Criterion> criteria, List<String> historyAnswers,
                         List<String> followupPrompts, String currentAnswer, String referenceAnswer,
                         String oralSummary, int maxScore) {
            this(sessionId, sessionQuestionId, interactionId, questionPrompt, criteria, historyAnswers,
                    followupPrompts, currentAnswer, referenceAnswer, oralSummary, maxScore, null);
        }
    }

    record Criterion(String code, String description, int weight, String ambiguityHint) {
    }

    enum QuestionKind { BASIC, MECHANISM }
    record Probe(String code, String prompt) {}
    record DeepGrade(int score, String evidence) {}

    /** 深挖问句与补漏目标单独校验。总分字段不参与结算。 */
    record AiResult(
            List<CriterionScore> criteria,
            double totalScore,
            int promptTokens,
            int completionTokens,
            boolean mock,
            String followupCode,
            QuestionKind kind,
            Probe probe,
            DeepGrade deepGrade) {
        public AiResult(List<CriterionScore> criteria, double totalScore, int promptTokens,
                        int completionTokens, boolean mock, String followupCode) {
            this(criteria, totalScore, promptTokens, completionTokens, mock, followupCode, null, null, null);
        }
    }

    record CriterionScore(String code, int score, String evidence, boolean missing, Integer evidenceAt) {
        public CriterionScore(String code, int score, String evidence, boolean missing) {
            this(code, score, evidence, missing, null);
        }
    }
}
