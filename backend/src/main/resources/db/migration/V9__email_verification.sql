-- 同一邮箱共用发送额度，验证码按用途独立。只保留每种用途的最新一条。
CREATE TABLE email_send_limits (
    email VARCHAR(320) PRIMARY KEY,
    last_sent_at TIMESTAMP WITH TIME ZONE,
    send_count INTEGER NOT NULL DEFAULT 0 CHECK (send_count BETWEEN 0 AND 10)
);

CREATE TABLE email_verification (
    email VARCHAR(320) NOT NULL,
    purpose VARCHAR(16) NOT NULL CHECK (purpose IN ('REGISTER', 'RESET')),
    code_hash VARCHAR(60) NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    failures INTEGER NOT NULL DEFAULT 0 CHECK (failures BETWEEN 0 AND 5),
    PRIMARY KEY (email, purpose)
);
