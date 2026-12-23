package com.shibo.coach.auth;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;

@Configuration(proxyBeanMethods = false)
@Profile("!test")
public class MailConfiguration {
    private static final Logger log = LoggerFactory.getLogger(MailConfiguration.class);

    @Bean
    VerificationMailer verificationMailer(Environment env) {
        String host = env.getProperty("SMTP_HOST", "");
        String port = env.getProperty("SMTP_PORT", "");
        String user = env.getProperty("SMTP_USER", "");
        String pass = env.getProperty("SMTP_PASS", "");
        String from = env.getProperty("SMTP_FROM", "");
        var fields = List.of(host, port, user, pass, from);
        if (List.of(env.getActiveProfiles()).equals(List.of("local")) && fields.stream().allMatch(String::isBlank)) {
            log.warn("本地开发模式，验证码仅输出到日志");
            return (email, purpose, code) -> log.info("[local] {} {} 验证码 {}", purpose, email, code);
        }
        if (fields.stream().anyMatch(String::isBlank)) {
            throw new IllegalStateException("必须完整配置 SMTP_HOST、SMTP_PORT、SMTP_USER、SMTP_PASS 和 SMTP_FROM");
        }
        if (!port.matches("[0-9]{1,5}") || Integer.parseInt(port) < 1 || Integer.parseInt(port) > 65535) {
            throw new IllegalStateException("SMTP_PORT 无效");
        }
        var sender = new JavaMailSenderImpl();
        sender.setHost(host);
        sender.setPort(Integer.parseInt(port));
        sender.setUsername(user);
        sender.setPassword(pass);
        sender.setDefaultEncoding("UTF-8");
        var props = sender.getJavaMailProperties();
        props.setProperty("mail.smtp.auth", "true");
        props.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        if (sender.getPort() == 465) {
            props.setProperty("mail.smtp.ssl.enable", "true");
        } else {
            props.setProperty("mail.smtp.starttls.enable", "true");
            props.setProperty("mail.smtp.starttls.required", "true");
        }
        props.setProperty("mail.smtp.connectiontimeout", "3000");
        props.setProperty("mail.smtp.timeout", "5000");
        props.setProperty("mail.smtp.writetimeout", "5000");
        return smtp(sender, from);
    }

    static VerificationMailer smtp(MailSender sender, String from) {
        return (email, purpose, code) -> {
            String action = purpose == EmailVerificationService.Purpose.REGISTER ? "注册账号" : "重置密码";
            var message = new SimpleMailMessage();
            message.setFrom(from);
            message.setTo(email);
            message.setSubject("Java 面试陪练 · " + action + "验证码");
            message.setText("你正在" + action + "，验证码为 " + code
                    + "，10 分钟内有效。请勿转发或告知他人。如非本人操作，请忽略此邮件。");
            try {
                sender.send(message);
            } catch (MailException ex) {
                // 邮件异常可能携带邮件正文或认证信息。
                log.warn("验证码邮件发送失败，异常类型 {}", ex.getClass().getSimpleName());
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "MAIL_FAILED", "邮件发送失败，请稍后重试");
            }
        };
    }
}
