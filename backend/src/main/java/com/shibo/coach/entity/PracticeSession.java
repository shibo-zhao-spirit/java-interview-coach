package com.shibo.coach.entity;

import java.time.Instant;
import java.util.UUID;

public class PracticeSession {
    private UUID id;
    private UUID userId;
    private String guestTokenHash;
    private String guestIpHash;
    private String status;
    private String category;
    private int questionCount;
    private int currentIndex;
    private Double totalScore;
    private Double maxScore;
    private String scoreStatus;
    private String requestKey;
    private Instant startedAt;
    private Instant settledAt;

    public PracticeSession() {}

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getUserId() { return userId; }
    public void setUserId(UUID userId) { this.userId = userId; }
    public String getGuestTokenHash() { return guestTokenHash; }
    public void setGuestTokenHash(String guestTokenHash) { this.guestTokenHash = guestTokenHash; }
    public String getGuestIpHash() { return guestIpHash; }
    public void setGuestIpHash(String guestIpHash) { this.guestIpHash = guestIpHash; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public int getQuestionCount() { return questionCount; }
    public void setQuestionCount(int questionCount) { this.questionCount = questionCount; }
    public int getCurrentIndex() { return currentIndex; }
    public void setCurrentIndex(int currentIndex) { this.currentIndex = currentIndex; }
    public Double getTotalScore() { return totalScore; }
    public void setTotalScore(Double totalScore) { this.totalScore = totalScore; }
    public Double getMaxScore() { return maxScore; }
    public void setMaxScore(Double maxScore) { this.maxScore = maxScore; }
    public String getScoreStatus() { return scoreStatus; }
    public void setScoreStatus(String scoreStatus) { this.scoreStatus = scoreStatus; }
    public String getRequestKey() { return requestKey; }
    public void setRequestKey(String requestKey) { this.requestKey = requestKey; }
    public Instant getStartedAt() { return startedAt; }
    public void setStartedAt(Instant startedAt) { this.startedAt = startedAt; }
    public Instant getSettledAt() { return settledAt; }
    public void setSettledAt(Instant settledAt) { this.settledAt = settledAt; }
}
