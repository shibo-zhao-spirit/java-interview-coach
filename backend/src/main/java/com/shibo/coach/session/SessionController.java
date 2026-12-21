package com.shibo.coach.session;

import com.shibo.coach.auth.ApiException;
import com.shibo.coach.auth.AuthSessionService;
import com.shibo.coach.config.AppProperties;
import com.shibo.coach.session.SessionModels.CategoryView;
import com.shibo.coach.session.SessionModels.SessionView;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * 轮次接口。登录身份走 coach_session Cookie；游客首次建轮时种 guest_token
 * HttpOnly Cookie，之后凭它认领轮次（IP 只计日限额，不认人）。
 */
@RestController
@RequestMapping("/api/v1")
public class SessionController {

    private final SessionService service;
    private final AnswerService answerService;
    private final AuthSessionService auth;
    private final AppProperties properties;

    public SessionController(SessionService service, AnswerService answerService,
                             AuthSessionService auth, AppProperties properties) {
        this.service = service;
        this.answerService = answerService;
        this.auth = auth;
        this.properties = properties;
    }

    public record CreateRequest(String category) {
    }

    @PostMapping("/sessions")
    public ResponseEntity<SessionView> create(
            @RequestHeader(value = "Idempotency-Key", required = false) String rawKey,
            @RequestBody(required = false) CreateRequest body,
            HttpServletRequest request) {
        if (rawKey == null || rawKey.trim().isEmpty() || rawKey.trim().length() > 128) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                    "Idempotency-Key 必须为 1..128 个字符");
        }
        String category = body == null ? null : body.category();
        if (category != null) {
            category = category.trim();
            if (category.isEmpty()) {
                category = null;
            } else if (category.length() > 64) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                        "category 长度不能超过 64");
            }
        }
        Identity identity = identity(request, true);
        SessionService.CreateResult result = service.create(
                identity.userId(), identity.guestToken(), request.getRemoteAddr(),
                rawKey.trim(), category);
        ResponseEntity.BodyBuilder builder = ResponseEntity
                .status(result.created() ? HttpStatus.CREATED : HttpStatus.OK);
        if (identity.newGuest()) {
            builder.header(HttpHeaders.SET_COOKIE, guestCookie(identity.guestToken()).toString());
        }
        return builder.body(result.view());
    }

    @GetMapping("/categories")
    public List<CategoryView> categories(HttpServletRequest request) {
        return service.categories(identity(request, false).userId());
    }

    @GetMapping("/sessions/{id}")
    public SessionView detail(@PathVariable UUID id, HttpServletRequest request) {
        Identity identity = identity(request, false);
        return service.detail(id, identity.userId(), identity.guestToken(),
                request.getRemoteAddr());
    }

    @PostMapping("/sessions/{id}/abandon")
    public SessionView abandon(@PathVariable UUID id, HttpServletRequest request) {
        Identity identity = identity(request, false);
        return service.abandon(id, identity.userId(), identity.guestToken(),
                request.getRemoteAddr());
    }

    @PostMapping("/sessions/{id}/questions/{questionId}/next")
    public SessionView next(@PathVariable UUID id, @PathVariable UUID questionId,
                            HttpServletRequest request) {
        Identity identity = identity(request, false);
        return service.next(id, questionId, identity.userId(), identity.guestToken(),
                request.getRemoteAddr());
    }

    @GetMapping("/sessions/{id}/report")
    public SessionModels.ReportView report(@PathVariable UUID id, HttpServletRequest request) {
        Identity identity = identity(request, false);
        return service.report(id, identity.userId(), identity.guestToken());
    }

    public record AnswerRequest(String answerText, UUID followupId) {
    }

    /** 提交回答并以 SSE 流式返回 AI 处理事件，契约见 docs/SSE-EVENTS.md。 */
    @PostMapping(value = "/sessions/{id}/questions/{questionId}/answers",
            produces = "text/event-stream")
    public ResponseEntity<StreamingResponseBody> answers(
            @PathVariable UUID id, @PathVariable UUID questionId,
            @RequestHeader(value = "Idempotency-Key", required = false) String rawKey,
            @RequestBody(required = false) AnswerRequest body,
            HttpServletRequest request) {
        if (rawKey == null || rawKey.trim().isEmpty() || rawKey.trim().length() > 128) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                    "Idempotency-Key 必须为 1..128 个字符");
        }
        String answerText = body == null || body.answerText() == null
                ? "" : body.answerText().trim();
        if (answerText.isEmpty() || answerText.length() > 2000) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                    "answerText 必须为 1..2000 个字符");
        }
        Identity identity = identity(request, false);
        AnswerService.Prepared prepared = answerService.prepare(id, questionId,
                identity.userId(), identity.guestToken(), rawKey.trim(), answerText, body.followupId(),
                request.getRemoteAddr());
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .header("X-Accel-Buffering", "no")
                .body(answerService.stream(prepared));
    }

    private Identity identity(HttpServletRequest request, boolean createGuestIfAbsent) {
        String sessionToken = null;
        String guest = null;
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (AuthSessionService.COOKIE_NAME.equals(cookie.getName())) {
                    sessionToken = cookie.getValue();
                } else if (SessionService.GUEST_COOKIE.equals(cookie.getName())) {
                    guest = cookie.getValue();
                }
            }
        }
        AuthSessionService.AuthenticatedUser user = auth.findByToken(sessionToken);
        if (user != null) {
            return new Identity(user.id(), null, false);
        }
        boolean fresh = (guest == null || guest.isBlank()) && createGuestIfAbsent;
        if (fresh) {
            guest = service.newGuestToken();
        }
        return new Identity(null, guest, fresh);
    }

    private ResponseCookie guestCookie(String token) {
        return ResponseCookie.from(SessionService.GUEST_COOKIE, token)
                .httpOnly(true)
                .secure(properties.cookieSecure())
                .path("/")
                .sameSite("Lax")
                .maxAge(Duration.ofDays(30))
                .build();
    }

    private record Identity(UUID userId, String guestToken, boolean newGuest) {
    }
}
