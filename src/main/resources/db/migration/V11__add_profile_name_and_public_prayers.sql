ALTER TABLE accounts ADD COLUMN name VARCHAR(80) NULL;

ALTER TABLE prayer_feed_topics
    DROP CHECK prayer_feed_topics_chk_1,
    ADD CONSTRAINT prayer_feed_topics_visibility CHECK (
        (visibility = 'GROUP' AND group_id IS NOT NULL)
        OR (visibility IN ('PRIVATE', 'FOLLOWERS', 'PUBLIC') AND group_id IS NULL)
    );
