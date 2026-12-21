package com.shibo.coach.mistake;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.Instant;
import java.util.UUID;

public record MistakeBookView(@JsonIgnore UUID id, UUID questionId, String title, String category,
                              Double latestScore, Double bestScore, Double maxScore, UUID latestSessionId,
                              boolean reportAvailable, Instant addedAt, Instant updatedAt) {
}