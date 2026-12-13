ALTER TABLE prayer_notification_preferences
    ADD COLUMN room_invite BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE prayer_notifications
    ADD COLUMN room_inviter_id BIGINT,
    ADD FOREIGN KEY (room_inviter_id) REFERENCES accounts(id) ON DELETE SET NULL;
