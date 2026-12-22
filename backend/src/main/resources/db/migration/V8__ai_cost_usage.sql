-- V2 的 ai_budget_usage 按 token 计数，保留原表，金额另建账本。1 元 = 1,000,000 微元。
CREATE TABLE ai_cost_usage (
    usage_date DATE PRIMARY KEY,
    reserved_micros BIGINT NOT NULL DEFAULT 0 CHECK (reserved_micros >= 0),
    used_micros BIGINT NOT NULL DEFAULT 0 CHECK (used_micros >= 0),
    breaker_state VARCHAR(16) NOT NULL DEFAULT 'CLOSED' CHECK (breaker_state IN ('CLOSED','OPEN')),
    breaker_reason VARCHAR(32),
    consecutive_failures INTEGER NOT NULL DEFAULT 0,
    retry_at TIMESTAMP WITH TIME ZONE,
    probe_token VARCHAR(36),
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
