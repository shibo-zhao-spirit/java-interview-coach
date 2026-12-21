package com.shibo.coach.web;

import com.shibo.coach.auth.ApiException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.http.HttpStatus;

public record KeysetPage<T>(List<T> items, String nextCursor, boolean hasMore) {

    public static int parseLimit(String value) {
        try {
            int limit = Integer.parseInt(value);
            if (limit >= 1 && limit <= 50) {
                return limit;
            }
        } catch (NumberFormatException ignored) {
            // Return the same validation response for malformed and out-of-range limits.
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "limit 必须为 1..50 的整数");
    }

    public static <T> KeysetPage<T> from(List<T> rows, int limit, Function<T, Cursor> cursor) {
        boolean hasMore = rows.size() > limit;
        List<T> items = List.copyOf(hasMore ? rows.subList(0, limit) : rows);
        return new KeysetPage<>(items, hasMore ? cursor.apply(items.getLast()).encode() : null, hasMore);
    }

    public record Cursor(Instant time, UUID id) {

        private String encode() {
            String value = time + "|" + id;
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(value.getBytes(StandardCharsets.US_ASCII));
        }

        public static Cursor decode(String value) {
            if (value == null || value.isEmpty()) {
                return new Cursor(null, null);
            }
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