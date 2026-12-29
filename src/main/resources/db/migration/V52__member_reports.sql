CREATE TABLE member_reports (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    member_id BIGINT NOT NULL,
    reporter_id BIGINT NOT NULL,
    reason VARCHAR(32) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    reviewed_at DATETIME(6) NULL,
    pending TINYINT GENERATED ALWAYS AS (IF(reviewed_at IS NULL, 1, NULL)) STORED,
    UNIQUE KEY one_open_member_report (member_id, reporter_id, pending),
    INDEX review_queue (pending, id),
    FOREIGN KEY (member_id) REFERENCES accounts(id) ON DELETE CASCADE,
    FOREIGN KEY (reporter_id) REFERENCES accounts(id) ON DELETE CASCADE,
    CHECK (member_id <> reporter_id)
);
