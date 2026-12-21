package com.shibo.coach.history;

import com.shibo.coach.auth.ApiException;
import com.shibo.coach.auth.AuthSessionService;
import com.shibo.coach.web.KeysetPage;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/history")
public class HistoryController {

    private final AuthSessionService auth;
    private final HistoryService history;

    public HistoryController(AuthSessionService auth, HistoryService history) {
        this.auth = auth;
        this.history = history;
    }

    @GetMapping
    public KeysetPage<HistoryModels.Item> list(
            @CookieValue(name = AuthSessionService.COOKIE_NAME, required = false) String token,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "10") String limit) {
        var user = auth.findByToken(token);
        if (user == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "需要登录");
        }
        return history.list(user.id(), cursor, limit);
    }
}