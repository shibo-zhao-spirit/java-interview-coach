package com.shibo.coach.history;

import com.shibo.coach.auth.ApiException;
import com.shibo.coach.mapper.PracticeSessionMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class HistoryService {

    private final PracticeSessionMapper sessions;

    public HistoryService(PracticeSessionMapper sessions) {
        this.sessions = sessions;
    }

    public HistoryModels.Page list(UUID userId, String cursor, String limitParam) {
        int limit;
        try {
            limit = Integer.parseInt(limitParam);
        } catch (NumberFormatException e) {
            throw invalidLimit();
        }
        if (limit < 1 || limit > 50) {
            throw invalidLimit();
        }
        Cursor boundary = cursor == null || cursor.isEmpty() ? null : Cursor.decode(cursor);
        var rows = sessions.findHistory(userId, boundary == null ? null : boundary.settledAt(),
                boundary == null ? null : boundary.id(), limit + 1);
        boolean hasMore = rows.size() > limit;
        List<HistoryModels.Item> items = List.copyOf(hasMore ? rows.subList(0, limit) : rows);
        String nextCursor = null;
        if (hasMore) {
            var last = items.getLast();
            nextCursor = new Cursor(last.settledAt(), last.sessionId()).encode();
        }
        return new HistoryModels.Page(items, nextCursor, hasMore);
    }

    private static ApiException invalidLimit() {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "limit 必须为 1..50 的整数");
    }

    private record Cursor(Instant settledAt, UUID id) {

        String encode() {
            String value = settledAt + "|" + id;
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(value.getBytes(StandardCharsets.US_ASCII));
        }

        static Cursor decode(String value) {
            try {
                if (value.length() > 100) {
                    throw new IllegalArgumentException();
                }
                String decoded = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.US_ASCII);
                int delimiter = decoded.indexOf('|');
                if (delimiter < 0 || delimiter > 30) {
                    throw new IllegalArgumentException();
                }
                var cursor = new Cursor(Instant.parse(decoded.substring(0, delimiter)),
                        UUID.fromString(decoded.substring(delimiter + 1)));
                if (!cursor.encode().equals(value)) {
                    throw new IllegalArgumentException();
                }
                return cursor;
            } catch (IllegalArgumentException | DateTimeParseException e) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "cursor 无效");
            }
        }
    }
}