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

    public enum Issue {
        INVALID_JSON, MISSING_FIELD, INVALID_TYPE, INVALID_SCORE, INVALID_CRITERIA,
        EVIDENCE_MISMATCH, EVIDENCE_TOO_LONG, AMBIGUOUS_SOURCE, REUSED_EVIDENCE, INVALID_DEEP_GRADE,
        OUTPUT_TRUNCATED
    }

    /** 仅保存固定原因和由本地代码构造的字段路径，不保留上游报文或 Jackson 异常。 */
    public static final class InvalidOutput extends AiException {
        private final Issue issue;
        private final String field;
        private final int length;

        public InvalidOutput(Issue issue, String field) {
            this(issue, field, -1);
        }

        public InvalidOutput(Issue issue, String field, int length) {
            this(issue, field, length, -1);
        }

        private InvalidOutput(Issue issue, String field, int length, long cost) {
            super("Invalid AI output", null, cost, false);
            this.issue = issue;
            this.field = field;
            this.length = length;
        }

        InvalidOutput withCost(long cost) {
            return new InvalidOutput(issue, field, length, cost);
        }

        public Issue issue() { return issue; }
        public String field() { return field; }
        public int length() { return length; }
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
