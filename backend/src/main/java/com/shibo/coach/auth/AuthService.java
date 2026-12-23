package com.shibo.coach.auth;

import com.shibo.coach.auth.AuthSessionService.AuthenticatedUser;
import com.shibo.coach.auth.AuthSessionService.CreatedSession;
import com.shibo.coach.config.AppProperties;
import com.shibo.coach.auth.EmailVerificationService.InvalidCode;
import com.shibo.coach.auth.EmailVerificationService.Purpose;
import com.shibo.coach.mapper.AuthSessionMapper;
import com.shibo.coach.entity.User;
import com.shibo.coach.mapper.DailyUsageMapper;
import com.shibo.coach.mapper.UserMapper;
import java.time.Instant;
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

/** 注册、登录和每日注册限流。 */
@Service
public class AuthService {

    private static final String DUMMY_BCRYPT_HASH =
            "$2a$10$7EqJtq98hPqEX7fNZaFWoO5tMrlqjz5ZDGx8p7r1y4RkWY9nXJr3K";
    private static final int REGISTER_DAILY_LIMIT = 5;
    private static final String REGISTER_SUBJECT_TYPE = "REGISTER_IP";

    private final UserMapper userMapper;
    private final DailyUsageMapper dailyUsageMapper;
    private final AuthSessionService sessionService;
    private final AuthSessionMapper sessions;
    private final EmailVerificationService verification;
    private final PasswordEncoder passwordEncoder;
    private final String timezone;

    public AuthService(
            UserMapper userMapper,
            DailyUsageMapper dailyUsageMapper,
            AuthSessionService sessionService,
            AuthSessionMapper sessions,
            EmailVerificationService verification,
            AppProperties properties) {
        this.userMapper = userMapper;
        this.dailyUsageMapper = dailyUsageMapper;
        this.sessionService = sessionService;
        this.sessions = sessions;
        this.verification = verification;
        this.passwordEncoder = new BCryptPasswordEncoder();
        this.timezone = properties.timezone();
    }

    public void sendCode(String rawEmail, Purpose purpose) {
        String email = normalizeEmail(rawEmail);
        validateEmail(email);
        verification.send(email, purpose);
    }

    @Transactional(noRollbackFor = InvalidCode.class)
    public Registration register(String rawEmail, String password, String code, String remoteAddress) {
        String email = normalizeEmail(rawEmail);
        validate(email, password);
        if (userMapper.findByEmail(email).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "邮箱已注册");
        }
        verification.consume(email, Purpose.REGISTER, code);
        LocalDate usageDate = LocalDate.now(ZoneId.of(timezone));
        String ipHash = TokenHasher.sha256Hex(remoteAddress == null ? "" : remoteAddress);

        int inserted = dailyUsageMapper.mergeIncrementIfBelowLimit(
                UUID.randomUUID(),
                REGISTER_SUBJECT_TYPE,
                ipHash,
                usageDate,
                REGISTER_DAILY_LIMIT);
        if (inserted == 0) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,
                    "REGISTER_RATE_LIMITED", "今日注册次数已达上限");
        }

        UUID userId = UUID.randomUUID();
        User user = new User(userId, email, passwordEncoder.encode(password), Instant.now(), null);
        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException ex) {
            // 异常必须继续向外抛，触发事务回滚，从而不消耗本次注册配额。
            throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "邮箱已注册");
        }

        CreatedSession session = sessionService.create(userId);
        return new Registration(new AuthenticatedUser(userId, email), session);
    }

    @Transactional(noRollbackFor = InvalidCode.class)
    public void resetPassword(String rawEmail, String password, String code) {
        String email = normalizeEmail(rawEmail);
        validate(email, password);
        verification.consume(email, Purpose.RESET, code);
        User user = userMapper.lockByEmail(email).filter(u -> u.getDisabledAt() == null)
                .orElseThrow(InvalidCode::new);
        userMapper.updatePasswordHashById(user.getId(), passwordEncoder.encode(password));
        sessions.deleteByUserId(user.getId());
    }

    @Transactional
    public AuthenticatedLogin login(String rawEmail, String password) {
        String email = normalizeEmail(rawEmail);
        if (!validPassword(password)) {
            passwordEncoder.matches(password == null ? "" : password, DUMMY_BCRYPT_HASH);
            throw invalidCredentials();
        }

        // 与改密串行，避免旧密码在会话清理之后又签出新会话。
        User user = userMapper.lockByEmail(email).orElse(null);
        String hash = user == null ? DUMMY_BCRYPT_HASH : user.getPasswordHash();
        boolean passwordMatches = passwordEncoder.matches(password, hash);
        if (user == null || user.getDisabledAt() != null || !passwordMatches) {
            throw invalidCredentials();
        }

        CreatedSession session = sessionService.create(user.getId());
        AuthenticatedUser authenticatedUser =
                new AuthenticatedUser(user.getId(), user.getEmail());
        return new AuthenticatedLogin(authenticatedUser, session);
    }

    private void validateEmail(String email) {
        if (email == null || email.length() > 320 || !email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "email 格式不合法");
        }
    }

    private void validate(String email, String password) {
        validateEmail(email);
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
}
