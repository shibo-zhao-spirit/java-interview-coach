package com.shibo.coach.ai;

/** AI 调用失败；负金额表示请求可能已计费，但无法核实。 */
public class AiException extends RuntimeException {
    private final long costMicros;
    private final boolean openImmediately;
    private final String reason;

    public AiException(String message) {
        this(message, null, -1, false);
    }

    public AiException(String message, Throwable cause, long costMicros, boolean openImmediately) {
        this(message, cause, costMicros, openImmediately, "PROVIDER_UNAVAILABLE");
    }

    AiException(String message, Throwable cause, long costMicros, boolean openImmediately, String reason) {
        super(message, cause);
        this.reason = reason;
        this.costMicros = costMicros;
        this.openImmediately = openImmediately;
    }

    public static final class TimedOut extends AiException {
        public TimedOut(Throwable cause) {
            super("AI request timed out", cause, -1, false);
        }
    }

    long costMicros() {
        return costMicros;
    }

    String reason() {
        return reason;
    }

    boolean openImmediately() {
        return openImmediately;
    }
}
