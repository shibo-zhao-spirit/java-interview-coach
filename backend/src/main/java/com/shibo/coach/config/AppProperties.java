package com.shibo.coach.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * 应用级配置，全部来自 application.yml / 环境变量。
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
        boolean cookieSecure,
        Ai ai) {

    public AppProperties(
            boolean mockEnabled,
            String timezone,
            int guestQuestionsPerSession,
            int guestSessionsPerDay,
            int userQuestionsPerSession,
            int userSessionsPerDay,
            String questionsPath) {
        this(mockEnabled, timezone, guestQuestionsPerSession, guestSessionsPerDay,
                userQuestionsPerSession, userSessionsPerDay, questionsPath, 7, true, Ai.defaults());
    }

    public AppProperties(
            boolean mockEnabled,
            String timezone,
            int guestQuestionsPerSession,
            int guestSessionsPerDay,
            int userQuestionsPerSession,
            int userSessionsPerDay,
            String questionsPath,
            int sessionDays,
            boolean cookieSecure) {
        this(mockEnabled, timezone, guestQuestionsPerSession, guestSessionsPerDay,
                userQuestionsPerSession, userSessionsPerDay, questionsPath, sessionDays,
                cookieSecure, Ai.defaults());
    }

    @ConstructorBinding
    public AppProperties {
        if (sessionDays <= 0) {
            sessionDays = 7;
        }
        if (ai == null) {
            ai = Ai.defaults();
        } else {
            ai = ai.withDefaults();
        }
    }

    public record Ai(
            String baseUrl,
            String model,
            String apiKey,
            int timeoutSeconds,
            int maxRetries,
            String dailyBudgetUnits) {

        public static Ai defaults() {
            return new Ai("https://api.deepseek.com", "deepseek-chat", "", 60, 2, "-1");
        }

        private Ai withDefaults() {
            Ai defaults = defaults();
            return new Ai(
                    baseUrl == null || baseUrl.isBlank() ? defaults.baseUrl() : baseUrl,
                    model == null || model.isBlank() ? defaults.model() : model,
                    apiKey == null ? defaults.apiKey() : apiKey,
                    timeoutSeconds <= 0 ? defaults.timeoutSeconds() : timeoutSeconds,
                    maxRetries < 0 ? defaults.maxRetries() : maxRetries,
                    dailyBudgetUnits == null ? defaults.dailyBudgetUnits() : dailyBudgetUnits);
        }
    }
}
