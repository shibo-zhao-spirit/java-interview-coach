package com.shibo.coach.auth;

import java.util.UUID;
import org.springframework.http.HttpStatus;

/** 带 HTTP 状态和稳定错误码的业务异常。 */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final UUID activeSessionId;
    private final Long retryAfterSeconds;

    public ApiException(HttpStatus status, String code, String message) {
        this(status, code, message, null, null);
    }

    public ApiException(int status, String code, String message) {
        this(HttpStatus.valueOf(status), code, message, null, null);
    }

    public ApiException(HttpStatus status, String code, String message,
                        UUID activeSessionId, Long retryAfterSeconds) {
        super(message);
        this.status = status;
        this.code = code;
        this.activeSessionId = activeSessionId;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    /** 建轮冲突时指向已有的进行中轮次，前端据此恢复；其余错误为 null。 */
    public UUID activeSessionId() {
        return activeSessionId;
    }

    /** 限额类错误建议的重试等待秒数；其余错误为 null。 */
    public Long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
