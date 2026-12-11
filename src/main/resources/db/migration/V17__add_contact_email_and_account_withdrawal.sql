ALTER TABLE accounts
    ADD COLUMN contact_email VARCHAR(254) COLLATE utf8mb4_0900_bin NULL,
    ADD COLUMN withdrawal_requested_at DATETIME(6) NULL,
    ADD CONSTRAINT uk_accounts_contact_email UNIQUE (contact_email),
    ADD INDEX idx_accounts_withdrawal (withdrawal_requested_at, id);
