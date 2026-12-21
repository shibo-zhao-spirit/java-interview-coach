package com.shibo.coach.entity;

import java.time.Instant;
import java.util.UUID;

public class SessionQuestion {
    private UUID id;
    private UUID sessionId;
    private UUID questionId;
    private int sortOrder;
    private String questionSnapshot;
    private String status;
    private int followUpCount;
    private int answerVersion;
    private Instant processingStartedAt;
    private String processingPhase;
    private String assessmentJson;
    private boolean mock;
    private String degradedCode;
    private String scoreStatus;
    private String scoreJson;
    private Double totalScore;
    private double maxScore;
    private UUID activeInteractionId;
    private Instant createdAt;

    public SessionQuestion() {}

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getSessionId() { return sessionId; }
    public void setSessionId(UUID sessionId) { this.sessionId = sessionId; }
    public UUID getQuestionId() { return questionId; }
    public void setQuestionId(UUID questionId) { this.questionId = questionId; }
    public int getSortOrder() { return sortOrder; }
    public void setSortOrder(int sortOrder) { this.sortOrder = sortOrder; }
    public String getQuestionSnapshot() { return questionSnapshot; }
    public void setQuestionSnapshot(String questionSnapshot) { this.questionSnapshot = questionSnapshot; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public int getFollowUpCount() { return followUpCount; }
    public void setFollowUpCount(int followUpCount) { this.followUpCount = followUpCount; }
    public int getAnswerVersion() { return answerVersion; }
    public void setAnswerVersion(int answerVersion) { this.answerVersion = answerVersion; }
    public Instant getProcessingStartedAt() { return processingStartedAt; }
    public void setProcessingStartedAt(Instant processingStartedAt) { this.processingStartedAt = processingStartedAt; }
    public String getProcessingPhase() { return processingPhase; }
    public void setProcessingPhase(String processingPhase) { this.processingPhase = processingPhase; }
    public String getAssessmentJson() { return assessmentJson; }
    public void setAssessmentJson(String assessmentJson) { this.assessmentJson = assessmentJson; }
    public boolean isMock() { return mock; }
    public void setMock(boolean mock) { this.mock = mock; }
    public String getDegradedCode() { return degradedCode; }
    public void setDegradedCode(String degradedCode) { this.degradedCode = degradedCode; }
    public String getScoreStatus() { return scoreStatus; }
    public void setScoreStatus(String scoreStatus) { this.scoreStatus = scoreStatus; }
    public String getScoreJson() { return scoreJson; }
    public void setScoreJson(String scoreJson) { this.scoreJson = scoreJson; }
    public Double getTotalScore() { return totalScore; }
    public void setTotalScore(Double totalScore) { this.totalScore = totalScore; }
    public double getMaxScore() { return maxScore; }
    public void setMaxScore(double maxScore) { this.maxScore = maxScore; }
    public UUID getActiveInteractionId() { return activeInteractionId; }
    public void setActiveInteractionId(UUID activeInteractionId) { this.activeInteractionId = activeInteractionId; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
