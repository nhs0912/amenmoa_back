ALTER TABLE prayer_feed_topics ADD COLUMN shared_until DATETIME(6) NULL;
ALTER TABLE prayer_feed_topics ADD COLUMN share_token CHAR(32) CHARACTER SET ascii COLLATE ascii_bin UNIQUE;
UPDATE prayer_feed_topics SET share_token = HEX(RANDOM_BYTES(16));

CREATE TABLE guest_prayers (
    topic_id BIGINT NOT NULL,
    guest CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    session_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    started_at DATETIME(6) NOT NULL,
    last_seconds INT NULL,
    total_seconds BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (topic_id, guest),
    FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE CASCADE
);
