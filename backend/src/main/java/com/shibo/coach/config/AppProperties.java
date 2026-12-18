package com.shibo.coach.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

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
        String questionsPath) {
}
