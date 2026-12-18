package com.shibo.coach.auth;

import com.shibo.coach.auth.AuthSessionService.AuthenticatedUser;
import com.shibo.coach.auth.AuthSessionService.CreatedSession;
import com.shibo.coach.config.AppProperties;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Locale;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;

/** 注册、登录和每日注册限流。 */
@Service
public class AuthService {

    private static final String DUMMY_BCRYPT_HASH =
            "$2a$10$7EqJtq98hPqEX7fNZaFWoO5tMrlqjz5ZDGx8p7r1y4RkWY9nXJr3K";

    private final JdbcTemplate jdbcTemplate;
    private final AuthSessionService sessionService;
    private final PasswordEncoder passwordEncoder;
    private final String timezone;

    public AuthService(
            JdbcTemplate jdbcTemplate,
            AuthSessionService sessionService,
            AppProperties properties) {
        this.jdbcTemplate = jdbcTemplate;
        this.sessionService = sessionService;
        this.passwordEncoder = new BCryptPasswordEncoder();
        this.timezone = properties.timezone();
    }

    @Transactional
    public Registration register(String rawEmail, String password, String remoteAddress) {
        String email = normalizeEmail(rawEmail);
        validate(email, password);
        LocalDate usageDate = LocalDate.now(ZoneId.of(timezone));
        String ipHash = TokenHasher.sha256Hex(remoteAddress == null ? "" : remoteAddress);

        // 条件 upsert 在同一行串行化并发注册，只有剩余配额内的请求能插入用户。
        int inserted = jdbcTemplate.update("""
                MERGE INTO daily_usage d
                USING (
                    SELECT CAST(? AS VARCHAR) AS st,
                        CAST(? AS VARCHAR) AS sh,
                        CAST(? AS DATE) AS ud
                ) src
                ON d.subject_type = src.st
                    AND d.subject_hash = src.sh
                    AND d.usage_date = src.ud
                WHEN MATCHED AND d.session_count < 5
                    THEN UPDATE SET session_count = d.session_count + 1
                WHEN NOT MATCHED
                    THEN INSERT (id, subject_type, subject_hash, usage_date, session_count)
                    VALUES (?, 'REGISTER_IP', ?, ?, 1)
                """, "REGISTER_IP", ipHash, usageDate, UUID.randomUUID(), ipHash, usageDate);
        if (inserted == 0) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,
                    "REGISTER_RATE_LIMITED", "今日注册次数已达上限");
        }

        UUID userId = UUID.randomUUID();
        try {
            jdbcTemplate.update("""
                    INSERT INTO users (id, email, password_hash, created_at)
                    VALUES (?, ?, ?, ?)
                    """, userId, email, passwordEncoder.encode(password), java.time.Instant.now());
        } catch (DuplicateKeyException ex) {
            throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "邮箱已注册");
        }
        CreatedSession session = sessionService.create(userId);
        return new Registration(new AuthenticatedUser(userId, email), session);
    }

    public AuthenticatedLogin login(String rawEmail, String password) {
        String email = normalizeEmail(rawEmail);
        if (!validPassword(password)) {
            passwordEncoder.matches(password == null ? "" : password, DUMMY_BCRYPT_HASH);
            throw invalidCredentials();
        }

        var users = jdbcTemplate.query("""
                SELECT id, email, password_hash, disabled_at
                FROM users WHERE email = ?
                """, (rs, rowNum) -> new LoginRow(
                rs.getObject("id", UUID.class),
                rs.getString("email"),
                rs.getString("password_hash"),
                rs.getObject("disabled_at") != null), email);

        LoginRow user = users.isEmpty() ? null : users.get(0);
        String hash = user == null ? DUMMY_BCRYPT_HASH : user.passwordHash();
        boolean passwordMatches = passwordEncoder.matches(password, hash);
        if (user == null || user.disabled() || !passwordMatches) {
            throw invalidCredentials();
        }
        CreatedSession session = sessionService.create(user.id());
        return new AuthenticatedLogin(new AuthenticatedUser(user.id(), user.email()), session);
    }

    private void validate(String email, String password) {
        if (email == null || email.length() > 320 || !email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "email 格式不合法");
        }
        if (!validPassword(password)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "password 长度必须为 8 到 72 个字符");
        }
    }

    private boolean validPassword(String password) {
        return password != null && password.length() >= 8 && password.length() <= 72;
    }

    private String normalizeEmail(String rawEmail) {
        return rawEmail == null ? "" : rawEmail.trim().toLowerCase(Locale.ROOT);
    }

    private ApiException invalidCredentials() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "邮箱或密码错误");
    }

    public record Registration(AuthenticatedUser user, CreatedSession session) {
    }

    public record AuthenticatedLogin(AuthenticatedUser user, CreatedSession session) {
    }

    private record LoginRow(UUID id, String email, String passwordHash, boolean disabled) {
    }
}
