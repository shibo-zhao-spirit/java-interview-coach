package com.shibo.coach.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * 应用级配置，全部来自 application.yml / 环境变量。
 * 限额数值放这里而不是写死在控制器里，方便上线后调整。
 */
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        boolean mockEnabled,
        String timezone,
        int guestQuestionsPerSession,
        int guestSessionsPerDay,
        int userQuestionsPerSession,
        int userSessionsPerDay,
        String questionsPath,
        int sessionDays,
        boolean cookieSecure) {

    /**
     * 保留旧签名，避免已有测试或代码直接构造配置时需要同步改动。
     */
    public AppProperties(
            boolean mockEnabled,
            String timezone,
            int guestQuestionsPerSession,
            int guestSessionsPerDay,
            int userQuestionsPerSession,
            int userSessionsPerDay,
            String questionsPath) {
        this(mockEnabled, timezone, guestQuestionsPerSession, guestSessionsPerDay,
                userQuestionsPerSession, userSessionsPerDay, questionsPath, 7, true);
    }

    @ConstructorBinding
    public AppProperties {
        if (sessionDays <= 0) {
            sessionDays = 7;
        }
    }
}
