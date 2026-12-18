-- Module 2: full schema. session_reports dropped per PLAN-v2 item 13;
-- totals/status live on practice_sessions.
CREATE TABLE users (
    id UUID PRIMARY KEY,
    email VARCHAR(320) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    disabled_at TIMESTAMP WITH TIME ZONE
);
CREATE TABLE auth_sessions (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id),
    token_hash VARCHAR(128) NOT NULL UNIQUE,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE questions (
    id UUID PRIMARY KEY,
    code VARCHAR(64) NOT NULL UNIQUE,
    category VARCHAR(64) NOT NULL,
    title VARCHAR(200) NOT NULL,
    prompt TEXT NOT NULL,
    reference_answer TEXT NOT NULL,
    oral_summary TEXT NOT NULL,
    visibility VARCHAR(16) NOT NULL CHECK (visibility IN ('public','private')),
    owner_user_id UUID REFERENCES users(id),
    active BOOLEAN NOT NULL DEFAULT TRUE,
    content_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK ((visibility='public' AND owner_user_id IS NULL) OR (visibility='private' AND owner_user_id IS NOT NULL))
);
CREATE TABLE question_criteria (
    id UUID PRIMARY KEY,
    question_id UUID NOT NULL REFERENCES questions(id) ON DELETE CASCADE,
    code VARCHAR(64) NOT NULL,
    description TEXT NOT NULL,
    weight INT NOT NULL CHECK (weight > 0),
    ambiguity_hint TEXT NOT NULL,
    sort_order INT NOT NULL,
    UNIQUE (question_id, code)
);
CREATE TABLE practice_sessions (
    id UUID PRIMARY KEY,
    user_id UUID REFERENCES users(id),
    guest_token_hash VARCHAR(128),
    guest_ip_hash VARCHAR(128),
    status VARCHAR(16) NOT NULL CHECK (status IN ('IN_PROGRESS','SETTLED','ABANDONED')),
    category VARCHAR(64),
    question_count INT NOT NULL,
    current_index INT NOT NULL DEFAULT 0,
    total_score DOUBLE PRECISION,
    max_score DOUBLE PRECISION,
    score_status VARCHAR(16) CHECK (score_status IN ('SCORED','DEGRADED','PARTIAL')),
    request_key VARCHAR(128),
    started_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    settled_at TIMESTAMP WITH TIME ZONE,
    CHECK (user_id IS NOT NULL OR guest_token_hash IS NOT NULL)
);
CREATE TABLE session_questions (
    id UUID PRIMARY KEY,
    session_id UUID NOT NULL REFERENCES practice_sessions(id) ON DELETE CASCADE,
    question_id UUID NOT NULL REFERENCES questions(id),
    sort_order INT NOT NULL,
    question_snapshot TEXT NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('ANSWERING','FOLLOW_UP','PROCESSING','SCORED','DEGRADED')),
    follow_up_count INT NOT NULL DEFAULT 0 CHECK (follow_up_count BETWEEN 0 AND 2),
    answer_version INT NOT NULL DEFAULT 0,
    processing_started_at TIMESTAMP WITH TIME ZONE,
    score_status VARCHAR(16) CHECK (score_status IN ('SCORED','DEGRADED')),
    score_json TEXT,
    total_score DOUBLE PRECISION,
    max_score DOUBLE PRECISION NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (session_id, question_id),
    UNIQUE (session_id, sort_order)
);
CREATE TABLE answer_submissions (
    id UUID PRIMARY KEY,
    session_question_id UUID NOT NULL REFERENCES session_questions(id) ON DELETE CASCADE,
    idempotency_key VARCHAR(128) NOT NULL,
    answer_text TEXT NOT NULL,
    kind VARCHAR(16) NOT NULL CHECK (kind IN ('INITIAL','FOLLOW_UP')),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (session_question_id, idempotency_key)
);
CREATE TABLE question_followups (
    id UUID PRIMARY KEY,
    session_question_id UUID NOT NULL REFERENCES session_questions(id) ON DELETE CASCADE,
    sequence_no INT NOT NULL CHECK (sequence_no BETWEEN 1 AND 2),
    prompt TEXT NOT NULL,
    target_criteria_json TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (session_question_id, sequence_no)
);
CREATE TABLE mistake_book_items (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id),
    question_id UUID NOT NULL REFERENCES questions(id),
    best_score DOUBLE PRECISION,
    latest_score DOUBLE PRECISION,
    latest_session_id UUID REFERENCES practice_sessions(id),
    added_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (user_id, question_id)
);
CREATE TABLE daily_usage (
    id UUID PRIMARY KEY,
    subject_type VARCHAR(16) NOT NULL CHECK (subject_type IN ('GUEST_IP','USER')),
    subject_hash VARCHAR(128) NOT NULL,
    usage_date DATE NOT NULL,
    session_count INT NOT NULL DEFAULT 0,
    UNIQUE (subject_type, subject_hash, usage_date)
);
CREATE TABLE ai_budget_usage (
    usage_date DATE PRIMARY KEY,
    reserved_units BIGINT NOT NULL DEFAULT 0,
    used_units BIGINT NOT NULL DEFAULT 0,
    breaker_state VARCHAR(16) NOT NULL DEFAULT 'CLOSED' CHECK (breaker_state IN ('CLOSED','OPEN')),
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_questions_category ON questions(category, visibility, active);
CREATE INDEX idx_sessions_user ON practice_sessions(user_id, started_at);
CREATE INDEX idx_sessions_guest ON practice_sessions(guest_token_hash, started_at);
