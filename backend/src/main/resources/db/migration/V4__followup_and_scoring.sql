-- Preserve the coarse question status contract. Only PROCESSING has sub-phases.
ALTER TABLE session_questions ADD COLUMN processing_phase VARCHAR(32)
    CHECK (processing_phase IN ('ASSESSING', 'GENERATING_FOLLOW_UP', 'SCORING'));
UPDATE session_questions SET processing_phase = 'SCORING' WHERE status = 'PROCESSING';
ALTER TABLE session_questions ADD COLUMN assessment_json TEXT;
ALTER TABLE session_questions ADD COLUMN mock BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE session_questions ADD COLUMN degraded_code VARCHAR(40);
ALTER TABLE question_criteria ADD COLUMN followup_prompt VARCHAR(300);
CREATE INDEX idx_processing_timeout ON session_questions(status, processing_started_at);
