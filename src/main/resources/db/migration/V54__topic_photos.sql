CREATE TABLE topic_photos (
    photo_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    owner_id BIGINT,
    topic_id BIGINT,
    position INT,
    ready BOOLEAN NOT NULL DEFAULT FALSE,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE SET NULL,
    FOREIGN KEY (owner_id) REFERENCES accounts(id) ON DELETE SET NULL,
    INDEX (topic_id, position),
    INDEX (owner_id, created_at)
);
