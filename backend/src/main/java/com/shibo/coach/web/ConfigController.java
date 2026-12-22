package com.shibo.coach.web;

import com.shibo.coach.ai.BudgetedAi;
import com.shibo.coach.auth.AuthSessionService;
import com.shibo.coach.config.AppProperties;
import com.shibo.coach.session.SessionService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 前端启动时先拉这份配置，知道游客/登录每轮几题、每天几轮，
 * 以及自己有没有进行中的轮次可恢复（activeSessionId）。
 * 只暴露公开数值，不返回 Key 和预算明细。
 */
@RestController
@RequestMapping("/api/v1")
public class ConfigController {

    private final AppProperties properties;
    private final AuthSessionService authSessions;
    private final SessionService sessions;
    private final BudgetedAi ai;

    public ConfigController(AppProperties properties, AuthSessionService authSessions,
                            SessionService sessions, BudgetedAi ai) {
        this.ai = ai;
        this.properties = properties;
        this.authSessions = authSessions;
        this.sessions = sessions;
    }

    @GetMapping("/config")
    public ConfigResponse config(HttpServletRequest request) {
        UUID userId = null;
        String guestToken = null;
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (AuthSessionService.COOKIE_NAME.equals(cookie.getName())) {
                    AuthSessionService.AuthenticatedUser user =
                            authSessions.findByToken(cookie.getValue());
                    if (user != null) {
                        userId = user.id();
                    }
                } else if (SessionService.GUEST_COOKIE.equals(cookie.getName())) {
                    guestToken = cookie.getValue();
                }
            }
        }
        var status = ai.status();
        return new ConfigResponse(
                ai.mockEnabled(), status.available(), status.open(), status.reason(),
                properties.timezone(),
                properties.guestQuestionsPerSession(),
                properties.guestSessionsPerDay(),
                properties.userQuestionsPerSession(),
                properties.userSessionsPerDay(),
                sessions.findActiveId(userId, guestToken),
                sessions.remainingSessionsToday(userId, request.getRemoteAddr()));
    }

    public record ConfigResponse(
            boolean mockEnabled,
            boolean aiAvailable,
            boolean aiBreakerOpen,
            String aiBreakerReason,
            String timezone,
            int guestQuestionsPerSession,
            int guestSessionsPerDay,
            int userQuestionsPerSession,
            int userSessionsPerDay,
            UUID activeSessionId,
            int remainingSessionsToday) {
    }
}
