CREATE TABLE prayer_group_requests (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    status ENUM('PENDING','APPROVED','REJECTED','REMOVED','LEFT') NOT NULL,
    requested_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    pending TINYINT GENERATED ALWAYS AS (IF(status = 'PENDING', 1, NULL)) STORED,
    UNIQUE KEY uq_pending_request (group_id, account_id, pending),
    INDEX (account_id, updated_at),
    INDEX (group_id, status, updated_at),
    FOREIGN KEY (group_id) REFERENCES prayer_groups(id) ON DELETE CASCADE,
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);
