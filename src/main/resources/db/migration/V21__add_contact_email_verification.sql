ALTER TABLE accounts
    ADD COLUMN pending_contact_email VARCHAR(254) NULL,
    ADD COLUMN contact_email_code VARCHAR(60) NULL,
    ADD COLUMN contact_email_code_sent_at DATETIME(6) NULL,
    ADD COLUMN contact_email_attempts INT NOT NULL DEFAULT 0;
