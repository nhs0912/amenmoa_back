ALTER TABLE web_push_subscriptions
    ADD COLUMN p256dh VARCHAR(88) CHARACTER SET ascii COLLATE ascii_bin,
    ADD COLUMN auth_secret VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin;

ALTER TABLE prayer_notification_preferences
    ADD COLUMN push_previews BOOLEAN NOT NULL DEFAULT FALSE;
