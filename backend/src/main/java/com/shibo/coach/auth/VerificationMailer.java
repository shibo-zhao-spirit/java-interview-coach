package com.shibo.coach.auth;

public interface VerificationMailer {
    void send(String email, EmailVerificationService.Purpose purpose, String code);
}
