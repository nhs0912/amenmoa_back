CREATE TABLE prayer_topic_timer_finishes (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    actor_id BIGINT NOT NULL,
    topic_id BIGINT NOT NULL,
    entry_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    seconds INT NOT NULL,
    UNIQUE (actor_id, entry_id),
    FOREIGN KEY (actor_id) REFERENCES accounts(id) ON DELETE CASCADE,
    FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE CASCADE
);

ALTER TABLE prayer_notifications
    ADD COLUMN timer_finish_id BIGINT,
    ADD FOREIGN KEY (timer_finish_id) REFERENCES prayer_topic_timer_finishes(id) ON DELETE CASCADE;
