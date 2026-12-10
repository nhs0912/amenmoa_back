ALTER TABLE prayer_topic_comments
    ADD COLUMN parent_id BIGINT NULL,
    ADD CONSTRAINT fk_prayer_comment_parent
        FOREIGN KEY (parent_id) REFERENCES prayer_topic_comments(id) ON DELETE SET NULL;

ALTER TABLE prayer_groups ADD COLUMN short_code VARCHAR(9) NULL;

UPDATE prayer_groups
SET short_code = INSERT(LPAD(CONV(HEX(RANDOM_BYTES(5)), 16, 32), 8, '0'), 5, 0, '-');

ALTER TABLE prayer_groups
    MODIFY short_code VARCHAR(9) NOT NULL,
    ADD UNIQUE KEY uq_prayer_group_short_code (short_code);
