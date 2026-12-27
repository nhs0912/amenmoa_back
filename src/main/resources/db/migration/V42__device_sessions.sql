CREATE TABLE device_sessions (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    subject_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    session_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    device VARCHAR(64) NOT NULL,
    registered BIGINT NOT NULL,
    last_seen BIGINT NOT NULL,
    revoked BIGINT NULL,
    UNIQUE KEY uq_device_session (subject_id, session_id),
    INDEX ix_device_recent (subject_id, registered),
    INDEX ix_recent_sessions (last_seen)
);
ALTER TABLE web_push_subscriptions ADD COLUMN session_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL;
