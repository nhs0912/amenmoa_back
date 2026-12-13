ALTER TABLE prayer_notification_preferences
    ADD COLUMN heart_alerts BOOLEAN NOT NULL DEFAULT TRUE;

CREATE TABLE prayer_topic_heart_events (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    topic_id BIGINT NOT NULL,
    actor_id BIGINT NOT NULL,
    UNIQUE (topic_id, actor_id),
    FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE CASCADE,
    FOREIGN KEY (actor_id) REFERENCES accounts(id) ON DELETE CASCADE
);

ALTER TABLE prayer_notifications
    ADD COLUMN heart_event_id BIGINT,
    ADD FOREIGN KEY (heart_event_id) REFERENCES prayer_topic_heart_events(id) ON DELETE CASCADE;
