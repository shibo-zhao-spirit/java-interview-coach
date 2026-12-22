package com.shibo.coach.session;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** 轮次接口的响应形状。快照里的参考答案、口述版和评分要点不出现在答题中响应里。 */
public final class SessionModels {

    private SessionModels() {
    }

    public record CategoryView(String category, long questionCount,
                               long publicQuestionCount, long privateQuestionCount) {
    }

    public record QuestionProgress(UUID id, UUID questionId, int sortOrder, String status,
                                   int followUpCount, int answerVersion,
                                   Double totalScore, double maxScore, boolean supplemented,
                                   String category, String title) {
    }

    /** 追问阶段查看原题的入口数据：原题 + 上一答 + 追问时间线（PLAN-v2 第 16 条）。 */
    public record OriginalQuestion(UUID questionId, String code, String category,
                                   String title, String prompt, int maxScore) {
    }

    public record AnswerView(UUID id, int sequenceNo, String kind, UUID followupId,
                             String answerText, Instant createdAt) {
    }

    public record FollowupView(UUID id, int sequenceNo, String prompt,
                               JsonNode targetCriteria, Instant createdAt) {
    }

    /** 当前题已评分/降级后才出现；降级时 score 为 null，附参考答案与口述版。 */
    public record ResultView(String scoreStatus, Double totalScore, double maxScore,
                             JsonNode score, String referenceAnswer, String oralSummary,
                             boolean mock, String degradedCode, String outcome) {
    }

    public record ReportQuestion(UUID id, int sortOrder, OriginalQuestion originalQuestion,
                                 int followUpCount, ResultView result) {
    }

    public record ReportView(UUID sessionId, String scoreStatus, Double totalScore,
                             double maxScore, double scoredMaxScore, List<ReportQuestion> questions) {
    }

    public record CurrentQuestion(UUID id, UUID questionId, int sortOrder, String status,
                                  int followUpCount, int answerVersion,
                                  Double totalScore, double maxScore, boolean supplemented,
                                  String category, String title, UUID activeInteractionId,
                                  String interactionStatus,
                                  OriginalQuestion originalQuestion,
                                  List<AnswerView> answers, List<FollowupView> followups,
                                  ResultView result) {
    }

    public record SessionView(UUID id, String status, String category,
                              boolean categoryFallback, int supplementedQuestionCount,
                              int questionCount, int currentIndex,
                              int remainingSessionsToday, UUID activeInteractionId,
                              List<QuestionProgress> questions, CurrentQuestion currentQuestion) {
    }
}
