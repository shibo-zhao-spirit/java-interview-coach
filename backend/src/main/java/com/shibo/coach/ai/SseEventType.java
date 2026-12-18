package com.shibo.coach.ai;

/** SSE 事件类型。 */
public enum SseEventType {
    STATUS("status"),
    TOKEN("token"),
    FOLLOWUP("followup"),
    SCORE("score"),
    DEGRADED("degraded"),
    ERROR("error"),
    DONE("done");

    private final String value;

    SseEventType(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }
}
