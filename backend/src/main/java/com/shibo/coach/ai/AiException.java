package com.shibo.coach.ai;

/** AI 调用失败；负用量表示请求可能已计费，但无法核实。 */
public class AiException extends RuntimeException {
    private final long usage;
    private final boolean openImmediately;

    public AiException(String message) {
        this(message, null, -1, false);
    }

    public AiException(String message, Throwable cause, long usage, boolean openImmediately) {
        super(message, cause);
        this.usage = usage;
        this.openImmediately = openImmediately;
    }

    public static final class TimedOut extends AiException {
        public TimedOut(Throwable cause) {
            super("AI request timed out", cause, -1, false);
        }
    }

    long usage() {
        return usage;
    }

    boolean openImmediately() {
        return openImmediately;
    }
}
