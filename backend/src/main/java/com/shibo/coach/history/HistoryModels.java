package com.shibo.coach.history;

import java.time.Instant;
import java.util.UUID;

public final class HistoryModels {

    private HistoryModels() {
    }

    public record Item(UUID sessionId, String category, int questionCount, Double totalScore,
                       double maxScore, double scoredMaxScore, String scoreStatus, Instant settledAt) {
    }
}