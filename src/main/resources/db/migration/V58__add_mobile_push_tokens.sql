CREATE TABLE mobile_push_tokens (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    account_id BIGINT NOT NULL,
    platform ENUM('IOS','ANDROID') NOT NULL,
    token VARCHAR(2048) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    device_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    session_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE (account_id, device_id),
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);

CREATE TABLE mobile_push_deliveries (
    notification_id BIGINT NOT NULL,
    token_id BIGINT NOT NULL,
    retry_after DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    PRIMARY KEY (notification_id, token_id),
    INDEX (retry_after),
    INDEX (expires_at),
    FOREIGN KEY (notification_id) REFERENCES prayer_notifications(id) ON DELETE CASCADE,
    FOREIGN KEY (token_id) REFERENCES mobile_push_tokens(id) ON DELETE CASCADE
);

CREATE TABLE prayer_reminder_schedule (
    account_id BIGINT PRIMARY KEY,
    last_sent_at DATETIME(6),
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);
