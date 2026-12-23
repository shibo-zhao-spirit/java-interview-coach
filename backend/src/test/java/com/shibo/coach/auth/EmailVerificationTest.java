package com.shibo.coach.auth;

import static com.shibo.coach.auth.EmailVerificationService.Purpose.REGISTER;
import static com.shibo.coach.auth.EmailVerificationService.Purpose.RESET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.convention.TestBean;

@SpringBootTest
class EmailVerificationTest {
    @Autowired EmailVerificationService service;
    @Autowired JdbcTemplate db;
    @MockitoBean VerificationMailer mailer;
    @TestBean Clock clock;

    final String email = UUID.randomUUID() + "@example.test";

    static Clock clock() {
        return Clock.fixed(Instant.parse("2026-10-10T04:00:00Z"), ZoneOffset.UTC);
    }

    private String issue() {
        service.send(email, REGISTER);
        var code = ArgumentCaptor.forClass(String.class);
        verify(mailer).send(eq(email), eq(REGISTER), code.capture());
        return code.getValue();
    }

    @Test
    void onlyHashStoredAndCodeIsSingleUseAndBoundToPurpose() {
        String code = issue();
        assertThat(code).matches("[0-9]{6}");
        assertThat(db.queryForObject("SELECT code_hash FROM email_verification WHERE email=?", String.class, email))
                .startsWith("$2").isNotEqualTo(code);
        assertThrows(EmailVerificationService.InvalidCode.class, () -> service.consume(email, RESET, code));
        service.consume(email, REGISTER, code);
        assertThrows(EmailVerificationService.InvalidCode.class, () -> service.consume(email, REGISTER, code));
    }

    @Test
    void fifthFailureInvalidatesEvenCorrectCode() {
        String code = issue();
        String wrong = code.equals("000000") ? "000001" : "000000";
        for (int i = 0; i < 5; i++) {
            assertThrows(EmailVerificationService.InvalidCode.class, () -> service.consume(email, REGISTER, wrong));
        }
        assertThat(db.queryForObject("SELECT failures FROM email_verification WHERE email=?", Integer.class, email))
                .isEqualTo(5);
        assertThrows(EmailVerificationService.InvalidCode.class, () -> service.consume(email, REGISTER, code));
    }

    @Test
    void expiresAfterTenMinutes() {
        String code = issue();
        Instant expiry = db.queryForObject("SELECT expires_at FROM email_verification WHERE email=?", Instant.class, email);
        assertThat(expiry).isEqualTo(clock.instant().plusSeconds(600));
        db.update("UPDATE email_verification SET expires_at=? WHERE email=?", clock.instant(), email);
        assertThrows(EmailVerificationService.InvalidCode.class, () -> service.consume(email, REGISTER, code));
    }

    @Test
    void resendReplacesPreviousCodeAndClearsFailures() {
        String first = issue();
        db.update("UPDATE email_send_limits SET last_sent_at=? WHERE email=?", clock.instant().minusSeconds(60), email);
        db.update("UPDATE email_verification SET failures=5 WHERE email=?", email);
        service.send(email, REGISTER);
        var codes = ArgumentCaptor.forClass(String.class);
        verify(mailer, times(2)).send(eq(email), eq(REGISTER), codes.capture());
        String latest = codes.getValue();
        if (!first.equals(latest)) {
            assertThrows(EmailVerificationService.InvalidCode.class, () -> service.consume(email, REGISTER, first));
        }
        service.consume(email, REGISTER, latest);
    }

    @Test
    void mailFailureRollsBackBothCodeAndQuota() {
        doThrow(new ApiException(503, "MAIL_FAILED", "发送失败")).when(mailer).send(eq(email), eq(REGISTER), anyString());
        assertThrows(ApiException.class, () -> service.send(email, REGISTER));
        assertThat(db.queryForObject("SELECT COUNT(*) FROM email_verification WHERE email=?", Integer.class, email)).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM email_send_limits WHERE email=?", Integer.class, email)).isZero();
    }

    @Test
    void sharedMinuteAndDailyLimits() {
        service.send(email, REGISTER);
        var ex = assertThrows(ApiException.class, () -> service.send(email, RESET));
        assertThat(ex.retryAfterSeconds()).isBetween(1L, 60L);
        for (int i = 1; i <= 10; i++) {
            db.update("UPDATE email_send_limits SET last_sent_at=? WHERE email=?", clock.instant().minusSeconds(60), email);
            if (i < 10) service.send(email, REGISTER);
        }
        verify(mailer, times(10)).send(eq(email), eq(REGISTER), anyString());
        assertThat(assertThrows(ApiException.class, () -> service.send(email, RESET)).code())
                .isEqualTo("EMAIL_RATE_LIMITED");
        db.update("UPDATE email_send_limits SET last_sent_at=? WHERE email=?", clock.instant().minusSeconds(86400), email);
        service.send(email, REGISTER);
    }

    @Test
    void parallelSendAndConsumptionOnlySucceedOnce() throws Exception {
        race(() -> service.send(email, REGISTER));
        var code = ArgumentCaptor.forClass(String.class);
        verify(mailer).send(eq(email), eq(REGISTER), code.capture());
        race(() -> service.consume(email, REGISTER, code.getValue()));
    }

    private void race(Runnable action) throws Exception {
        Callable<Boolean> run = () -> {
            try {
                action.run();
                return true;
            } catch (ApiException e) {
                return false;
            }
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(run);
            var b = pool.submit(run);
            assertThat(a.get()).isNotEqualTo(b.get());
        }
    }
}
