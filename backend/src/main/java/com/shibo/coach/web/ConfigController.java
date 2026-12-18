package com.shibo.coach.web;

import com.shibo.coach.config.AppProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 前端启动时先拉这份配置，知道游客/登录每轮几题、每天几轮。
 * 只暴露公开数值，不返回 Key 和预算明细。
 */
@RestController
@RequestMapping("/api/v1")
public class ConfigController {

    private final AppProperties properties;

    public ConfigController(AppProperties properties) {
        this.properties = properties;
    }

    @GetMapping("/config")
    public ConfigResponse config() {
        return new ConfigResponse(
                properties.mockEnabled(),
                properties.timezone(),
                properties.guestQuestionsPerSession(),
                properties.guestSessionsPerDay(),
                properties.userQuestionsPerSession(),
                properties.userSessionsPerDay());
    }

    public record ConfigResponse(
            boolean mockEnabled,
            String timezone,
            int guestQuestionsPerSession,
            int guestSessionsPerDay,
            int userQuestionsPerSession,
            int userSessionsPerDay) {
    }
}
