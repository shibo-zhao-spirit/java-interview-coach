package com.shibo.coach.entity;

import java.time.Instant;
import java.util.UUID;

public class QuestionFollowup {
    private UUID id;
    private UUID sessionQuestionId;
    private int sequenceNo;
    private String prompt;
    private String targetCriteriaJson;
    private Instant createdAt;

    public QuestionFollowup() {}

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getSessionQuestionId() { return sessionQuestionId; }
    public void setSessionQuestionId(UUID sessionQuestionId) { this.sessionQuestionId = sessionQuestionId; }
    public int getSequenceNo() { return sequenceNo; }
    public void setSequenceNo(int sequenceNo) { this.sequenceNo = sequenceNo; }
    public String getPrompt() { return prompt; }
    public void setPrompt(String prompt) { this.prompt = prompt; }
    public String getTargetCriteriaJson() { return targetCriteriaJson; }
    public void setTargetCriteriaJson(String targetCriteriaJson) { this.targetCriteriaJson = targetCriteriaJson; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
