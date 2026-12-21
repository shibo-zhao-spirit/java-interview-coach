-- H2 (PostgreSQL mode) and PostgreSQL compatible review fixes.
-- Module 4 must translate duplicate active-session/request-key constraint
-- violations to HTTP 409 and include activeSessionId; this migration only adds
-- the database guard, as session creation endpoints are out of this module's scope.

-- CHECK enforces exactly one identity for both engines.
ALTER TABLE practice_sessions ADD CONSTRAINT ck_session_exactly_one_identity
    CHECK ((user_id IS NOT NULL AND guest_token_hash IS NULL)
        OR (user_id IS NULL AND guest_token_hash IS NOT NULL));

-- H2 does not support PostgreSQL partial indexes. Generated nullable key columns
-- emulate one-IN_PROGRESS-per-subject uniqueness on both H2 and PostgreSQL:
-- unique constraints permit multiple NULL values.
ALTER TABLE practice_sessions ADD COLUMN active_user_id UUID GENERATED ALWAYS AS
    (CASE WHEN status = 'IN_PROGRESS' THEN user_id ELSE NULL END) STORED;
ALTER TABLE practice_sessions ADD COLUMN active_guest_token_hash VARCHAR(128) GENERATED ALWAYS AS
    (CASE WHEN status = 'IN_PROGRESS' THEN guest_token_hash ELSE NULL END) STORED;
ALTER TABLE practice_sessions ADD CONSTRAINT uq_active_session_user UNIQUE (active_user_id);
ALTER TABLE practice_sessions ADD CONSTRAINT uq_active_session_guest UNIQUE (active_guest_token_hash);
ALTER TABLE practice_sessions ADD CONSTRAINT uq_session_request_key UNIQUE (request_key);

ALTER TABLE session_questions ADD COLUMN active_interaction_id UUID;

ALTER TABLE answer_submissions ADD COLUMN sequence_no INT NOT NULL DEFAULT 0;
ALTER TABLE answer_submissions ADD COLUMN followup_id UUID REFERENCES question_followups(id);
ALTER TABLE answer_submissions ADD CONSTRAINT ck_answer_sequence_nonnegative CHECK (sequence_no >= 0);
ALTER TABLE answer_submissions ADD CONSTRAINT ck_answer_followup_sequence
    CHECK ((kind = 'INITIAL' AND sequence_no = 0 AND followup_id IS NULL)
        OR (kind = 'FOLLOW_UP' AND sequence_no > 0 AND followup_id IS NOT NULL));
ALTER TABLE answer_submissions ADD CONSTRAINT uq_answer_interaction
    UNIQUE (session_question_id, sequence_no);
ALTER TABLE answer_submissions ADD CONSTRAINT uq_answer_followup UNIQUE (followup_id);
ALTER TABLE session_questions ADD CONSTRAINT fk_session_active_interaction
    FOREIGN KEY (active_interaction_id) REFERENCES question_followups(id);
ALTER TABLE session_questions ADD CONSTRAINT uq_session_active_interaction UNIQUE (active_interaction_id);

-- Rebuild the table to remove V2's inline CHECK on both H2 and PostgreSQL.
-- Use a temporary name so the original table's indexes and constraints can be
-- dropped before its name is reused.
CREATE TABLE daily_usage_new (
    id UUID PRIMARY KEY,
    subject_type VARCHAR(32) NOT NULL
        CHECK (subject_type IN ('GUEST_IP','USER','REGISTER_IP')),
    subject_hash VARCHAR(128) NOT NULL,
    usage_date DATE NOT NULL,
    session_count INT NOT NULL CHECK (session_count >= 0),
    CONSTRAINT uq_daily_usage_subject_date UNIQUE (subject_type, subject_hash, usage_date)
);
INSERT INTO daily_usage_new (id, subject_type, subject_hash, usage_date, session_count)
    SELECT id, subject_type, subject_hash, usage_date, session_count FROM daily_usage;
DROP TABLE daily_usage;
ALTER TABLE daily_usage_new RENAME TO daily_usage;

ALTER TABLE users ADD CONSTRAINT ck_users_email_lower CHECK (email = LOWER(email));
ALTER TABLE question_criteria ADD CONSTRAINT ck_question_criteria_weight CHECK (weight BETWEEN 1 AND 100);
ALTER TABLE practice_sessions ADD CONSTRAINT ck_session_question_count CHECK (question_count BETWEEN 1 AND 20);
ALTER TABLE practice_sessions ADD CONSTRAINT ck_session_current_index CHECK (current_index >= 0);
ALTER TABLE session_questions ADD CONSTRAINT ck_session_answer_version CHECK (answer_version >= 0);
ALTER TABLE session_questions ADD CONSTRAINT ck_session_max_score CHECK (max_score > 0);
ALTER TABLE session_questions ADD CONSTRAINT ck_session_total_score CHECK (total_score IS NULL OR total_score >= 0);
ALTER TABLE practice_sessions ADD CONSTRAINT ck_practice_total_score CHECK (total_score IS NULL OR total_score >= 0);
ALTER TABLE practice_sessions ADD CONSTRAINT ck_practice_max_score CHECK (max_score IS NULL OR max_score > 0);
ALTER TABLE ai_budget_usage ADD CONSTRAINT ck_ai_budget_nonnegative CHECK (reserved_units >= 0 AND used_units >= 0);

CREATE INDEX idx_auth_sessions_user ON auth_sessions(user_id);
CREATE INDEX idx_session_questions_question ON session_questions(question_id);
CREATE INDEX idx_questions_owner ON questions(owner_user_id);
CREATE INDEX idx_answer_submissions_followup ON answer_submissions(followup_id);
