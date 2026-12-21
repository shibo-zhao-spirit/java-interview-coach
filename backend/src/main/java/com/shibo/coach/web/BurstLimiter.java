package com.shibo.coach.web;

import com.shibo.coach.auth.ApiException;
import com.shibo.coach.auth.TokenHasher;
import com.shibo.coach.mapper.BurstLimitMapper;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 可信来源 IP 与操作各用独立短窗；数据库裁决计数，不把活跃客户端堆在 JVM。 */
@Service
public class BurstLimiter {

    public enum Route {
        START, ANSWER, LOGIN
    }

    private final BurstLimitMapper mapper;
    private final Clock clock;
    private final int windowSeconds;
    private final int startLimit;
    private final int answerLimit;
    private final int loginLimit;

    public BurstLimiter(BurstLimitMapper mapper, Clock clock,
                        @Value("${app.burst.window-seconds:60}") int windowSeconds,
                        @Value("${app.burst.start-limit:12}") int startLimit,
                        @Value("${app.burst.answer-limit:20}") int answerLimit,
                        @Value("${app.burst.login-limit:8}") int loginLimit) {
        if (windowSeconds <= 0 || windowSeconds > 3600
                || startLimit <= 0 || answerLimit <= 0 || loginLimit <= 0) {
            throw new IllegalArgumentException("API 短窗须在 1..3600 秒内且各路由上限必须为正整数");
        }
        this.mapper = mapper;
        this.clock = clock;
        this.windowSeconds = windowSeconds;
        this.startLimit = startLimit;
        this.answerLimit = answerLimit;
        this.loginLimit = loginLimit;
    }

    @Transactional
    public void check(Route route, String remoteAddress) {
        long now = clock.instant().getEpochSecond();
        long start = windowStart(now);
        int limit = switch (route) {
            case START -> startLimit;
            case ANSWER -> answerLimit;
            case LOGIN -> loginLimit;
        };
        String ipHash = TokenHasher.sha256Hex(remoteAddress == null ? "" : remoteAddress);
        mapper.createBucket(start, route.name(), ipHash);
        if (mapper.increment(start, route.name(), ipHash, limit) == 0) {
            // floor(epochSecond) 使这里自然向上取整；即使数据库等待跨窗也至少返回 1 秒。
            long retryAfter = Math.max(1L, start + windowSeconds - clock.instant().getEpochSecond());
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "BURST_RATE_LIMITED",
                    "请求太频繁，请稍后重试", null, retryAfter);
        }
    }

    /** 只清理已过期窗口，最近上一窗保留给可能还在结束中的事务。 */
    @Scheduled(fixedDelay = 60_000)
    public void cleanup() {
        mapper.deleteBefore(windowStart(clock.instant().getEpochSecond()) - windowSeconds);
    }

    private long windowStart(long epochSecond) {
        return epochSecond - Math.floorMod(epochSecond, windowSeconds);
    }
}
