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
            Set<String> confirmedCodes,
            long repairDeadlineNanos) {
        public AiRequest(UUID sessionId, UUID sessionQuestionId, UUID interactionId,
                         String questionPrompt, List<Criterion> criteria, List<String> historyAnswers,
                         List<String> followupPrompts, String currentAnswer, String referenceAnswer,
                         String oralSummary, int maxScore, String deepTarget, Set<String> confirmedCodes) {
            this(sessionId, sessionQuestionId, interactionId, questionPrompt, criteria, historyAnswers,
                    followupPrompts, currentAnswer, referenceAnswer, oralSummary, maxScore, deepTarget, confirmedCodes, 0);
        }

        AiRequest repair(Set<String> pending, long deadline) {
            var confirmed = criteria.stream().map(Criterion::code).filter(code -> !pending.contains(code))
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            return new AiRequest(sessionId, sessionQuestionId, interactionId, questionPrompt, criteria, historyAnswers,
                    followupPrompts, currentAnswer, referenceAnswer, oralSummary, maxScore, deepTarget, confirmed, deadline);
        }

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
    record DeepGrade(Integer score, String evidence) {}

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

    record CriterionScore(String code, Integer score, String evidence, boolean missing, Integer evidenceAt,
                          boolean evidenceUnavailable, boolean conceptError) {
        public CriterionScore(String code, Integer score, String evidence, boolean missing, Integer evidenceAt,
                              boolean evidenceUnavailable) {
            this(code, score, evidence, missing, evidenceAt, evidenceUnavailable, false);
        }

        public CriterionScore(String code, Integer score, String evidence, boolean missing, Integer evidenceAt) {
            this(code, score, evidence, missing, evidenceAt, false);
        }

        public CriterionScore(String code, int score, String evidence, boolean missing) {
            this(code, score, evidence, missing, null);
        }
    }
}
