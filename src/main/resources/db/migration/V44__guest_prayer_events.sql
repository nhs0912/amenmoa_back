CREATE TABLE guest_prayer_events (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    topic_id BIGINT NOT NULL,
    guest CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    seconds INT NOT NULL,
    finished_at DATETIME(6) NOT NULL,
    INDEX ix_guest_finish (finished_at, topic_id, guest),
    FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE CASCADE
);
