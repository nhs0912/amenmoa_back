ALTER TABLE accounts
    ADD COLUMN avatar_version CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN avatar_png MEDIUMBLOB NULL;

ALTER TABLE prayer_feed_topics
    ADD INDEX prayer_topic_author_timeline (author_id, id);

CREATE TABLE prayer_topic_comment_hearts (
    comment_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    PRIMARY KEY (comment_id, account_id),
    FOREIGN KEY (comment_id) REFERENCES prayer_topic_comments(id) ON DELETE CASCADE,
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);
