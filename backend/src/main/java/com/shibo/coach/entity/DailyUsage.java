package com.shibo.coach.entity;

import java.time.LocalDate;
import java.util.UUID;

public class DailyUsage {
    private UUID id;
    private String subjectType;
    private String subjectHash;
    private LocalDate usageDate;
    private int sessionCount;

    public DailyUsage() {}

    public DailyUsage(UUID id, String subjectType, String subjectHash,
                      LocalDate usageDate, int sessionCount) {
        this.id = id;
        this.subjectType = subjectType;
        this.subjectHash = subjectHash;
        this.usageDate = usageDate;
        this.sessionCount = sessionCount;
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getSubjectType() { return subjectType; }
    public void setSubjectType(String subjectType) { this.subjectType = subjectType; }
    public String getSubjectHash() { return subjectHash; }
    public void setSubjectHash(String subjectHash) { this.subjectHash = subjectHash; }
    public LocalDate getUsageDate() { return usageDate; }
    public void setUsageDate(LocalDate usageDate) { this.usageDate = usageDate; }
    public int getSessionCount() { return sessionCount; }
    public void setSessionCount(int sessionCount) { this.sessionCount = sessionCount; }
}
