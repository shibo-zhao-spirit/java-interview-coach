CREATE TABLE api_burst_usage (
    window_start BIGINT NOT NULL,
    route VARCHAR(16) NOT NULL,
    ip_hash VARCHAR(64) NOT NULL,
    hits INTEGER NOT NULL CHECK (hits >= 0),
    PRIMARY KEY (window_start, route, ip_hash)
);
