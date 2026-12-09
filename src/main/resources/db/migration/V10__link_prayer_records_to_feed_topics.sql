ALTER TABLE prayer_records
    ADD COLUMN topic_id BIGINT NULL,
    ADD INDEX prayer_records_topic_participation (topic_id, account_id, seconds),
    ADD CONSTRAINT prayer_records_topic_fk
        FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE SET NULL;
