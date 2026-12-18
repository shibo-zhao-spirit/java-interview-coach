package com.shibo.coach.mapper;

import com.shibo.coach.entity.AuthSession;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Mapper
public interface AuthSessionMapper {
    int insert(AuthSession session);
    Optional<AuthSession> findByTokenHash(@Param("tokenHash") String tokenHash);
    Optional<AuthSession> findValidByTokenHash(@Param("tokenHash") String tokenHash,
                                               @Param("now") Instant now);
    List<AuthSession> findByUserId(@Param("userId") UUID userId);
    int deleteByTokenHash(@Param("tokenHash") String tokenHash);
    int deleteExpired(@Param("now") Instant now);
    int deleteByUserId(@Param("userId") UUID userId);
}
