package com.shibo.coach.auth;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mock.env.MockEnvironment;

@ExtendWith(OutputCaptureExtension.class)
class MailConfigurationTest {
    private final MailConfiguration config = new MailConfiguration();

    @Test
    void onlyExplicitLocalWithAllFieldsEmptyMayLog(CapturedOutput out) {
        var env = new MockEnvironment();
        assertThatIllegalStateException().isThrownBy(() -> config.verificationMailer(env));
        env.setActiveProfiles("prod", "local");
        assertThatIllegalStateException().isThrownBy(() -> config.verificationMailer(env));
        env.setActiveProfiles("local");
        config.verificationMailer(env).send("test@example.test", EmailVerificationService.Purpose.RESET, "012345");
        assertThat(out.getOut()).contains("验证码 012345");
        env.setProperty("SMTP_HOST", "localhost");
        assertThatIllegalStateException().isThrownBy(() -> config.verificationMailer(env));
    }

    @Test
    void sendAndFailureNeverLogCode(CapturedOutput out) {
        var sender = mock(MailSender.class);
        var mailer = MailConfiguration.smtp(sender, "coach@example.test");
        var message = ArgumentCaptor.forClass(SimpleMailMessage.class);
        mailer.send("to@example.test", EmailVerificationService.Purpose.REGISTER, "012345");
        verify(sender).send(message.capture());
        assertThat(message.getValue().getTo()).containsExactly("to@example.test");
        assertThat(message.getValue().getText()).contains("注册", "012345", "10 分钟");
        doThrow(new MailSendException("secret 654321")).when(sender).send(any(SimpleMailMessage.class));
        assertThatThrownBy(() -> mailer.send("to@example.test", EmailVerificationService.Purpose.RESET, "654321"))
                .isInstanceOf(ApiException.class).hasMessage("邮件发送失败，请稍后重试");
        assertThat(out.getAll()).doesNotContain("012345", "654321", "secret");
    }
}
