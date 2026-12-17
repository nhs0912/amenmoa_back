CREATE TABLE prayer_topic_recipients (
    topic_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    PRIMARY KEY (topic_id, account_id),
    INDEX idx_prayer_topic_recipients_account (account_id, topic_id),
    FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE CASCADE,
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);

ALTER TABLE prayer_feed_topics
    DROP CHECK prayer_feed_topics_visibility,
    ADD CONSTRAINT prayer_feed_topics_visibility CHECK (
        (visibility = 'GROUP' AND group_id IS NOT NULL)
        OR (visibility IN ('PRIVATE', 'FOLLOWERS', 'FRIENDS', 'PUBLIC') AND group_id IS NULL)
    );
