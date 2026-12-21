-- OPEN + probe_token 表示半开；retry_at 为空表示日预算熔断，只在新日期重新计量。
ALTER TABLE ai_budget_usage ADD COLUMN consecutive_failures INTEGER NOT NULL DEFAULT 0;
ALTER TABLE ai_budget_usage ADD COLUMN retry_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE ai_budget_usage ADD COLUMN probe_token VARCHAR(36);
