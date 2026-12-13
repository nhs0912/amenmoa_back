ALTER TABLE prayer_notification_preferences
    ALTER COLUMN comments SET DEFAULT TRUE,
    ALTER COLUMN room_start SET DEFAULT TRUE,
    ALTER COLUMN push_previews SET DEFAULT TRUE,
    ADD COLUMN timer_start_alerts BOOLEAN NOT NULL DEFAULT TRUE;

-- Earlier alerts were sent anonymously.
ALTER TABLE prayer_topic_timer_starts
    ADD COLUMN actor_shared BOOLEAN NOT NULL DEFAULT FALSE;
