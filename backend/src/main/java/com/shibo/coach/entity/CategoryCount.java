package com.shibo.coach.entity;

public class CategoryCount {
    private String category;
    private long questionCount;
    private long publicQuestionCount;
    private long privateQuestionCount;

    public CategoryCount() {}

    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public long getQuestionCount() { return questionCount; }
    public void setQuestionCount(long questionCount) { this.questionCount = questionCount; }
    public long getPublicQuestionCount() { return publicQuestionCount; }
    public void setPublicQuestionCount(long publicQuestionCount) { this.publicQuestionCount = publicQuestionCount; }
    public long getPrivateQuestionCount() { return privateQuestionCount; }
    public void setPrivateQuestionCount(long privateQuestionCount) { this.privateQuestionCount = privateQuestionCount; }
}
