package com.shibo.coach.mapper;

import com.shibo.coach.auth.EmailVerificationService.Purpose;
import java.time.Instant;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface EmailVerificationMapper {
    record Limit(Instant lastSentAt, int sendCount) {}
    record Verification(String codeHash, Instant expiresAt, int failures) {}

    void ensureLimit(String email);
    Limit lockLimit(String email);
    void recordSend(String email, Instant now, int count);
    Verification lockCode(String email, Purpose purpose);
    void insert(String email, Purpose purpose, String hash, Instant expiresAt);
    void fail(String email, Purpose purpose);
    void delete(String email, Purpose purpose);
}
