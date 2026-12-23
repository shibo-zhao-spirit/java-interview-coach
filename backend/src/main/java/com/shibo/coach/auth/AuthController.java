package com.shibo.coach.auth;

import com.shibo.coach.auth.AuthModels.Credentials;
import com.shibo.coach.auth.AuthModels.EmailRequest;
import com.shibo.coach.auth.AuthModels.VerifiedCredentials;
import com.shibo.coach.auth.EmailVerificationService.Purpose;
import com.shibo.coach.auth.AuthModels.UserResponse;
import com.shibo.coach.auth.AuthSessionService.AuthenticatedUser;
import com.shibo.coach.auth.AuthSessionService.CreatedSession;
import com.shibo.coach.web.BurstLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 会话令牌只经 HttpOnly Cookie 传输，不进入响应 JSON。 */
@RestController
@RequestMapping("/api/v1")
public class AuthController {

    private final AuthService authService;
    private final AuthSessionService sessionService;
    private final boolean cookieSecure;
    private final BurstLimiter burst;

    public AuthController(AuthService authService, AuthSessionService sessionService,
            com.shibo.coach.config.AppProperties properties, BurstLimiter burst) {
        this.authService = authService;
        this.sessionService = sessionService;
        this.cookieSecure = properties.cookieSecure();
        this.burst = burst;
    }

    @PostMapping("/auth/register/code")
    public ResponseEntity<Void> registerCode(@Valid @RequestBody EmailRequest body) {
        authService.sendCode(body.email(), Purpose.REGISTER);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/auth/password-reset/code")
    public ResponseEntity<Void> resetCode(@Valid @RequestBody EmailRequest body) {
        authService.sendCode(body.email(), Purpose.RESET);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/auth/password-reset")
    public ResponseEntity<Void> reset(@Valid @RequestBody VerifiedCredentials body) {
        authService.resetPassword(body.email(), body.password(), body.code());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/auth/register")
    public ResponseEntity<UserResponse> register(
            @Valid @RequestBody VerifiedCredentials credentials, HttpServletRequest request) {
        AuthService.Registration registration = authService.register(
                credentials.email(), credentials.password(), credentials.code(), request.getRemoteAddr());
        return ResponseEntity.status(201)
                .header(HttpHeaders.SET_COOKIE, cookie(registration.session(), false).toString())
                .body(response(registration.user()));
    }

    @PostMapping("/auth/login")
    public ResponseEntity<UserResponse> login(@Valid @RequestBody Credentials credentials, HttpServletRequest request) {
        burst.check(BurstLimiter.Route.LOGIN, request.getRemoteAddr());
        AuthService.AuthenticatedLogin login = authService.login(credentials.email(), credentials.password());
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie(login.session(), false).toString())
                .body(response(login.user()));
    }

    @PostMapping("/auth/logout")
    public ResponseEntity<Void> logout(
            @CookieValue(name = AuthSessionService.COOKIE_NAME, required = false) String token) {
        sessionService.deleteByToken(token);
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, cookie(null, true).toString())
                .build();
    }

    @GetMapping("/me")
    public UserResponse me(
            @CookieValue(name = AuthSessionService.COOKIE_NAME, required = false) String token) {
        AuthenticatedUser user = sessionService.findByToken(token);
        if (user == null) {
            sessionService.deleteExpiredForToken(token);
            throw new ApiException(org.springframework.http.HttpStatus.UNAUTHORIZED,
                    "UNAUTHENTICATED", "需要登录");
        }
        return response(user);
    }

    private ResponseCookie cookie(CreatedSession session, boolean clear) {
        long age = clear ? 0 : Math.max(1, Duration.between(java.time.Instant.now(), session.expiresAt()).getSeconds());
        return ResponseCookie.from(AuthSessionService.COOKIE_NAME, clear ? "" : session.token())
                .httpOnly(true)
                .secure(cookieSecure)
                .path("/")
                .sameSite("Lax")
                .maxAge(age)
                .build();
    }

    private UserResponse response(AuthenticatedUser user) {
        return new UserResponse(user.id().toString(), user.email());
    }
}
