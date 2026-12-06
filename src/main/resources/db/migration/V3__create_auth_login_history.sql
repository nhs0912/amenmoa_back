CREATE TABLE auth_login_history (
    id BIGINT NOT NULL AUTO_INCREMENT,
    account_id BIGINT NULL,
    outcome VARCHAR(16) COLLATE utf8mb4_0900_bin NOT NULL,
    occurred_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    KEY idx_auth_login_history_account_time (account_id, occurred_at),
    KEY idx_auth_login_history_time (occurred_at),
    CONSTRAINT chk_auth_login_history_outcome CHECK (outcome IN ('SUCCESS', 'FAILURE')),
    CONSTRAINT fk_auth_login_history_account FOREIGN KEY (account_id) REFERENCES accounts (id) ON DELETE SET NULL
) ENGINE = InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
