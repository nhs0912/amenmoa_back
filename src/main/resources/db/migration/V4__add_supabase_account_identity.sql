ALTER TABLE accounts
    MODIFY COLUMN email VARCHAR(254) COLLATE utf8mb4_0900_bin NULL,
    MODIFY COLUMN nickname_key VARCHAR(255) COLLATE utf8mb4_0900_bin NULL,
    MODIFY COLUMN password_hash VARCHAR(60) NULL,
    ADD COLUMN supabase_user_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD CONSTRAINT uk_accounts_supabase_user_id UNIQUE (supabase_user_id),
    ADD CONSTRAINT chk_accounts_auth_identity CHECK (
        supabase_user_id IS NOT NULL OR
        (email IS NOT NULL AND nickname_key IS NOT NULL AND password_hash IS NOT NULL)
    );
