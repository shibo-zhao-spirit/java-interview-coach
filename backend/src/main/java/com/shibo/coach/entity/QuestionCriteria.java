package com.shibo.coach.entity;

import java.util.UUID;

public class QuestionCriteria {
    private UUID id;
    private UUID questionId;
    private String code;
    private String description;
    private int weight;
    private String ambiguityHint;
    private String followupPrompt;
    private int sortOrder;

    public QuestionCriteria() {}

    public QuestionCriteria(UUID id, UUID questionId, String code, String description,
                            int weight, String ambiguityHint, int sortOrder) {
        this.id = id;
        this.questionId = questionId;
        this.code = code;
        this.description = description;
        this.weight = weight;
        this.ambiguityHint = ambiguityHint;
        this.sortOrder = sortOrder;
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getQuestionId() { return questionId; }
    public void setQuestionId(UUID questionId) { this.questionId = questionId; }
    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public int getWeight() { return weight; }
    public void setWeight(int weight) { this.weight = weight; }
    public String getAmbiguityHint() { return ambiguityHint; }
    public void setAmbiguityHint(String ambiguityHint) { this.ambiguityHint = ambiguityHint; }
    public String getFollowupPrompt() { return followupPrompt; }
    public void setFollowupPrompt(String followupPrompt) { this.followupPrompt = followupPrompt; }
    public int getSortOrder() { return sortOrder; }
    public void setSortOrder(int sortOrder) { this.sortOrder = sortOrder; }
}
