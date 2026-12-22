package com.shibo.coach.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 应用级配置，全部来自 application.yml / 环境变量。
 */
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        String timezone,
        int guestQuestionsPerSession,
        int guestSessionsPerDay,
        int userQuestionsPerSession,
        int userSessionsPerDay,
        String questionsPath,
        int sessionDays,
        boolean cookieSecure,
        Ai ai) {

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
            int timeoutSeconds,
            String dailyBudget) {

        public static Ai defaults() {
            return new Ai("https://dashscope.aliyuncs.com/compatible-mode/v1", "deepseek-v4.1-flash", 60, "");
        }

        private Ai withDefaults() {
            Ai defaults = defaults();
            return new Ai(
                    baseUrl == null || baseUrl.isBlank() ? defaults.baseUrl() : baseUrl,
                    model == null || model.isBlank() ? defaults.model() : model,
                    timeoutSeconds <= 0 ? defaults.timeoutSeconds() : timeoutSeconds,
                    dailyBudget == null ? defaults.dailyBudget() : dailyBudget);
        }
    }
}
