ALTER TABLE prayer_notification_preferences
    ADD COLUMN follow_alerts BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN share_prayer_start BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN notification_previews BOOLEAN NOT NULL DEFAULT TRUE;

CREATE TABLE prayer_topic_timer_starts (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    actor_id BIGINT NOT NULL,
    topic_id BIGINT NOT NULL,
    session_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    UNIQUE (actor_id, topic_id, session_id),
    FOREIGN KEY (actor_id) REFERENCES accounts(id) ON DELETE CASCADE,
    FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE CASCADE
);

ALTER TABLE prayer_notifications
    ADD COLUMN follower_id BIGINT,
    ADD COLUMN timer_start_id BIGINT,
    ADD FOREIGN KEY (follower_id) REFERENCES accounts(id) ON DELETE CASCADE,
    ADD FOREIGN KEY (timer_start_id) REFERENCES prayer_topic_timer_starts(id) ON DELETE CASCADE;
