package com.shibo.coach.auth;

import com.shibo.coach.config.AppProperties;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Cookie 保存随机不透明令牌，数据库仅保存其摘要。 */
@Service
public class AuthSessionService {

    public static final String COOKIE_NAME = "coach_session";
    public static final Duration TOKEN_COOKIE_AGE_FLOOR = Duration.ofSeconds(1);

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbcTemplate;
    private final int sessionDays;

    public AuthSessionService(JdbcTemplate jdbcTemplate, AppProperties properties) {
        this.jdbcTemplate = jdbcTemplate;
        this.sessionDays = properties.sessionDays();
    }

    @Transactional
    public CreatedSession create(UUID userId) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Instant now = Instant.now();
        Instant expiresAt = now.plus(Duration.ofDays(sessionDays));
        jdbcTemplate.update("""
                INSERT INTO auth_sessions (id, user_id, token_hash, expires_at, created_at)
                VALUES (?, ?, ?, ?, ?)
                """, UUID.randomUUID(), userId, TokenHasher.sha256Hex(token), expiresAt, now);
        return new CreatedSession(token, expiresAt);
    }

    @Transactional(readOnly = true)
    public AuthenticatedUser findByToken(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        return jdbcTemplate.query("""
                SELECT u.id, u.email
                FROM auth_sessions s
                JOIN users u ON u.id = s.user_id
                WHERE s.token_hash = ? AND s.expires_at > ? AND u.disabled_at IS NULL
                """, rs -> rs.next()
                ? new AuthenticatedUser(rs.getObject("id", UUID.class), rs.getString("email"))
                : null, TokenHasher.sha256Hex(token), Instant.now());
    }

    @Transactional
    public void deleteByToken(String token) {
        if (token != null && !token.isBlank()) {
            jdbcTemplate.update("DELETE FROM auth_sessions WHERE token_hash = ?", TokenHasher.sha256Hex(token));
        }
    }

    @Transactional
    public void deleteExpiredForToken(String token) {
        if (token != null && !token.isBlank()) {
            jdbcTemplate.update("""
                    DELETE FROM auth_sessions WHERE token_hash = ? AND expires_at <= ?
                    """, TokenHasher.sha256Hex(token), Instant.now());
        }
    }

    public record CreatedSession(String token, Instant expiresAt) {
    }

    public record AuthenticatedUser(UUID id, String email) {
    }
}
