CREATE TABLE prayer_topic_mentions (
    topic_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    mentioned_at DATETIME(6) NOT NULL,
    PRIMARY KEY (topic_id, account_id),
    INDEX (mentioned_at, account_id),
    FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE CASCADE,
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);

CREATE TABLE prayer_mention_digests (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    account_id BIGINT NOT NULL,
    prayer_day DATE NOT NULL,
    UNIQUE (account_id, prayer_day),
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);

CREATE TABLE prayer_mention_digest_topics (
    digest_id BIGINT NOT NULL,
    topic_id BIGINT NOT NULL,
    participants BIGINT NOT NULL,
    prayer_seconds BIGINT NOT NULL,
    PRIMARY KEY (digest_id, topic_id),
    FOREIGN KEY (digest_id) REFERENCES prayer_mention_digests(id) ON DELETE CASCADE,
    FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE CASCADE
);

ALTER TABLE prayer_notifications
    ADD COLUMN digest_id BIGINT,
    ADD FOREIGN KEY (digest_id) REFERENCES prayer_mention_digests(id) ON DELETE CASCADE;

ALTER TABLE prayer_notification_preferences
    ADD COLUMN mentions BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN mention_digest BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE prayer_records ADD INDEX prayer_records_topic_day (topic_id, prayed_at);
