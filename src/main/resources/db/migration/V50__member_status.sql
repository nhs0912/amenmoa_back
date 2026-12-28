ALTER TABLE accounts ADD COLUMN member_status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    ADD CONSTRAINT chk_member_status CHECK (member_status IN ('ACTIVE','INACTIVE','LOCKED'));

-- Locked users cannot sign in, but their public content remains available.
CREATE SQL SECURITY INVOKER VIEW visible_accounts AS
SELECT id, nickname, nickname_key, name, private_profile, avatar_version, avatar_png,
       withdrawal_requested_at, role, created_at
FROM accounts WHERE member_status <> 'INACTIVE';
