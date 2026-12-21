package com.shibo.coach.entity;

import java.time.Instant;
import java.util.UUID;

public record MistakeBookItem(UUID id, UUID userId, UUID questionId,
                              Double bestScore, Double latestScore, UUID latestSessionId,
                              Instant addedAt, Instant updatedAt) {}
