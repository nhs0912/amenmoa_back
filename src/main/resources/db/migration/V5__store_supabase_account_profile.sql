ALTER TABLE accounts
    ADD COLUMN supabase_email VARCHAR(254) NULL,
    ADD COLUMN supabase_providers JSON NULL,
    ADD COLUMN supabase_profile_issued_at BIGINT NULL;
