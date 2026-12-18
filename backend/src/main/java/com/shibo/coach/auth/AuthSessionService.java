package com.shibo.coach.auth;

import com.shibo.coach.config.AppProperties;
import com.shibo.coach.entity.AuthSession;
import com.shibo.coach.entity.User;
import com.shibo.coach.mapper.AuthSessionMapper;
import com.shibo.coach.mapper.UserMapper;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Cookie 保存随机不透明令牌，数据库仅保存其摘要。 */
@Service
public class AuthSessionService {

    public static final String COOKIE_NAME = "coach_session";
    public static final Duration TOKEN_COOKIE_AGE_FLOOR = Duration.ofSeconds(1);

    private static final SecureRandom RANDOM = new SecureRandom();

    private final AuthSessionMapper authSessionMapper;
    private final UserMapper userMapper;
    private final int sessionDays;

    public AuthSessionService(
            AuthSessionMapper authSessionMapper,
            UserMapper userMapper,
            AppProperties properties) {
        this.authSessionMapper = authSessionMapper;
        this.userMapper = userMapper;
        this.sessionDays = properties.sessionDays();
    }

    @Transactional
    public CreatedSession create(UUID userId) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Instant now = Instant.now();
        Instant expiresAt = now.plus(Duration.ofDays(sessionDays));
        AuthSession session = new AuthSession(
                UUID.randomUUID(),
                userId,
                TokenHasher.sha256Hex(token),
                expiresAt,
                now);
        authSessionMapper.insert(session);
        return new CreatedSession(token, expiresAt);
    }

    @Transactional(readOnly = true)
    public AuthenticatedUser findByToken(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        return authSessionMapper.findValidByTokenHash(TokenHasher.sha256Hex(token), Instant.now())
                .map(session -> session.getUserId())
                .flatMap(userMapper::findById)
                .filter(user -> user.getDisabledAt() == null)
                .map(user -> new AuthenticatedUser(user.getId(), user.getEmail()))
                .orElse(null);
    }

    @Transactional
    public void deleteByToken(String token) {
        if (token != null && !token.isBlank()) {
            authSessionMapper.deleteByTokenHash(TokenHasher.sha256Hex(token));
        }
    }

    @Transactional
    public void deleteExpiredForToken(String token) {
        if (token != null && !token.isBlank()) {
            // 先确认已过期，再按原摘要删除；有效会话不受影响。
            String tokenHash = TokenHasher.sha256Hex(token);
            authSessionMapper.findByTokenHash(tokenHash)
                    .filter(session -> !session.getExpiresAt().isAfter(Instant.now()))
                    .ifPresent(session -> authSessionMapper.deleteByTokenHash(tokenHash));
        }
    }

    public record CreatedSession(String token, Instant expiresAt) {
    }

    public record AuthenticatedUser(UUID id, String email) {
    }
}
