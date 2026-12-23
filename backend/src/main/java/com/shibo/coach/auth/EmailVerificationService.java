package com.shibo.coach.auth;

import com.shibo.coach.config.AppProperties;
import com.shibo.coach.mapper.EmailVerificationMapper;
import com.shibo.coach.mapper.UserMapper;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EmailVerificationService {
    public enum Purpose { REGISTER, RESET }

    public static class InvalidCode extends ApiException {
        InvalidCode() {
            super(HttpStatus.BAD_REQUEST, "INVALID_CODE", "验证码错误或已失效，请检查或重新获取");
        }
    }

    private final SecureRandom random = new SecureRandom();
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private final EmailVerificationMapper mapper;
    private final UserMapper users;
    private final VerificationMailer mailer;
    private final ZoneId zone;
    private final Clock clock;

    public EmailVerificationService(EmailVerificationMapper mapper, UserMapper users,
            VerificationMailer mailer, AppProperties properties, Clock clock) {
        this.clock = clock;
        this.mapper = mapper;
        this.users = users;
        this.mailer = mailer;
        this.zone = ZoneId.of(properties.timezone());
    }

    @Transactional
    public void send(String email, Purpose purpose) {
        mapper.ensureLimit(email);
        var limit = mapper.lockLimit(email);
        Instant now = clock.instant();
        var today = now.atZone(zone).toLocalDate();
        int count = 0;
        if (limit.lastSentAt() != null) {
            Instant next = limit.lastSentAt().plusSeconds(60);
            if (now.isBefore(next)) {
                throw limited("请稍后再发送验证码", now, next);
            }
            if (today.equals(limit.lastSentAt().atZone(zone).toLocalDate())) {
                count = limit.sendCount();
                if (count >= 10) {
                    throw limited("今日验证码发送次数已达上限", now, today.plusDays(1).atStartOfDay(zone).toInstant());
                }
            }
        }

        var user = users.findByEmail(email);
        if (purpose == Purpose.REGISTER && user.isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "邮箱已注册");
        }
        mapper.recordSend(email, now, count + 1);
        mapper.delete(email, purpose);
        // 未注册或禁用的邮箱也执行相同的重置限频，不创建可用的重置码。
        if (purpose == Purpose.RESET && (user.isEmpty() || user.get().getDisabledAt() != null)) {
            return;
        }
        String code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        mapper.insert(email, purpose, encoder.encode(code), now.plusSeconds(600));
        mailer.send(email, purpose, code);
    }

    // 与建号、改密在同一事务中消费。仅验证码错误时提交错误次数。
    @Transactional(noRollbackFor = InvalidCode.class)
    public void consume(String email, Purpose purpose, String code) {
        var stored = mapper.lockCode(email, purpose);
        if (stored == null || stored.failures() >= 5 || !clock.instant().isBefore(stored.expiresAt())) {
            throw new InvalidCode();
        }
        if (!encoder.matches(code, stored.codeHash())) {
            mapper.fail(email, purpose);
            throw new InvalidCode();
        }
        mapper.delete(email, purpose);
    }

    private ApiException limited(String message, Instant now, Instant next) {
        long seconds = Duration.between(now, next).plusNanos(999_999_999).toSeconds();
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "EMAIL_RATE_LIMITED", message, null, seconds);
    }
}
