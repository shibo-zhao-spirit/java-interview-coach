package com.shibo.coach.entity;

import java.time.Instant;
import java.util.UUID;

public class Question {
    private UUID id;
    private String code;
    private String category;
    private String title;
    private String prompt;
    private String referenceAnswer;
    private String oralSummary;
    private String visibility;
    private UUID ownerUserId;
    private boolean active;
    private String contentHash;
    private Instant createdAt;
    private Instant updatedAt;

    public Question() {}

    public Question(UUID id, String code, String category, String title, String prompt,
                    String referenceAnswer, String oralSummary, String visibility,
                    UUID ownerUserId, boolean active, String contentHash,
                    Instant createdAt, Instant updatedAt) {
        this.id = id;
        this.code = code;
        this.category = category;
        this.title = title;
        this.prompt = prompt;
        this.referenceAnswer = referenceAnswer;
        this.oralSummary = oralSummary;
        this.visibility = visibility;
        this.ownerUserId = ownerUserId;
        this.active = active;
        this.contentHash = contentHash;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getPrompt() { return prompt; }
    public void setPrompt(String prompt) { this.prompt = prompt; }
    public String getReferenceAnswer() { return referenceAnswer; }
    public void setReferenceAnswer(String referenceAnswer) { this.referenceAnswer = referenceAnswer; }
    public String getOralSummary() { return oralSummary; }
    public void setOralSummary(String oralSummary) { this.oralSummary = oralSummary; }
    public String getVisibility() { return visibility; }
    public void setVisibility(String visibility) { this.visibility = visibility; }
    public UUID getOwnerUserId() { return ownerUserId; }
    public void setOwnerUserId(UUID ownerUserId) { this.ownerUserId = ownerUserId; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
    public String getContentHash() { return contentHash; }
    public void setContentHash(String contentHash) { this.contentHash = contentHash; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
