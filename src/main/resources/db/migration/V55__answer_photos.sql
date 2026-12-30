ALTER TABLE topic_photos
    ADD COLUMN answer_id BIGINT,
    ADD INDEX (answer_id, position),
    ADD FOREIGN KEY (answer_id) REFERENCES prayer_topic_answers(id) ON DELETE SET NULL;
