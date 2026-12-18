package com.shibo.coach.ai;

/** AI 调用或响应校验失败。 */
public class AiException extends RuntimeException {
    private final boolean retryable;

    public AiException(String message) {
        this(message, false);
    }

    public AiException(String message, boolean retryable) {
        super(message);
        this.retryable = retryable;
    }

    public AiException(String message, Throwable cause, boolean retryable) {
        super(message, cause);
        this.retryable = retryable;
    }

    public boolean retryable() {
        return retryable;
    }
}
