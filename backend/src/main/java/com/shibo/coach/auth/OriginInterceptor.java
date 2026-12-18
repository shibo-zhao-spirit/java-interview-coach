package com.shibo.coach.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/** 写请求若携带 Origin，必须与请求 Host 相同。 */
@Component
public class OriginInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String origin = request.getHeader("Origin");
        if (origin == null || origin.isBlank() || !isWriteMethod(request.getMethod())) {
            return true;
        }
        String host = request.getHeader("Host");
        try {
            URI originUri = URI.create(origin);
            if (host != null && host.equalsIgnoreCase(originUri.getRawAuthority())) {
                return true;
            }
        } catch (IllegalArgumentException ignored) {
            // 非法 Origin 按跨源拒绝。
        }
        throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN,
                "ORIGIN_FORBIDDEN", "请求来源不允许");
    }

    private boolean isWriteMethod(String method) {
        return HttpMethod.POST.matches(method) || HttpMethod.PUT.matches(method)
                || HttpMethod.PATCH.matches(method) || HttpMethod.DELETE.matches(method);
    }
}
