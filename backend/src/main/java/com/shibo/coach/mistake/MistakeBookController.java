package com.shibo.coach.mistake;

import com.shibo.coach.auth.ApiException;
import com.shibo.coach.auth.AuthSessionService;
import com.shibo.coach.web.KeysetPage;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/mistakes")
public class MistakeBookController {

    private final AuthSessionService auth;
    private final MistakeBookService mistakes;

    public MistakeBookController(AuthSessionService auth, MistakeBookService mistakes) {
        this.auth = auth;
        this.mistakes = mistakes;
    }

    @GetMapping
    public KeysetPage<MistakeBookView> list(
            @CookieValue(name = AuthSessionService.COOKIE_NAME, required = false) String token,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "10") String limit) {
        return mistakes.list(userId(token), cursor, limit);
    }

    @DeleteMapping("/{questionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(
            @CookieValue(name = AuthSessionService.COOKIE_NAME, required = false) String token,
            @PathVariable UUID questionId) {
        mistakes.remove(userId(token), questionId);
    }

    private UUID userId(String token) {
        var user = auth.findByToken(token);
        if (user == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "需要登录");
        }
        return user.id();
    }
}