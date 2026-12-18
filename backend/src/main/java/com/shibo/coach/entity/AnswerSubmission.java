package com.shibo.coach.entity;

import java.time.Instant;
import java.util.UUID;

public class AnswerSubmission {
    private UUID id;
    private UUID sessionQuestionId;
    private String idempotencyKey;
    private String answerText;
    private String kind;
    private int sequenceNo;
    private UUID followupId;
    private Instant createdAt;

    public AnswerSubmission() {}

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getSessionQuestionId() { return sessionQuestionId; }
    public void setSessionQuestionId(UUID sessionQuestionId) { this.sessionQuestionId = sessionQuestionId; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public void setIdempotencyKey(String idempotencyKey) { this.idempotencyKey = idempotencyKey; }
    public String getAnswerText() { return answerText; }
    public void setAnswerText(String answerText) { this.answerText = answerText; }
    public String getKind() { return kind; }
    public void setKind(String kind) { this.kind = kind; }
    public int getSequenceNo() { return sequenceNo; }
    public void setSequenceNo(int sequenceNo) { this.sequenceNo = sequenceNo; }
    public UUID getFollowupId() { return followupId; }
    public void setFollowupId(UUID followupId) { this.followupId = followupId; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
