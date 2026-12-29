CREATE TABLE member_blocks (
    blocker_id BIGINT NOT NULL,
    blocked_id BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (blocker_id, blocked_id),
    FOREIGN KEY (blocker_id) REFERENCES accounts(id) ON DELETE CASCADE,
    FOREIGN KEY (blocked_id) REFERENCES accounts(id) ON DELETE CASCADE,
    CHECK (blocker_id <> blocked_id)
);
CREATE SQL SECURITY INVOKER VIEW blocked_pairs AS
SELECT blocker_id AS viewer_id, blocked_id AS other_id FROM member_blocks
UNION ALL SELECT blocked_id, blocker_id FROM member_blocks;

CREATE TABLE hidden_topics (
    viewer_id BIGINT NOT NULL,
    topic_id BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (viewer_id, topic_id),
    FOREIGN KEY (viewer_id) REFERENCES accounts(id) ON DELETE CASCADE,
    FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE CASCADE
);
CREATE TABLE topic_reports (
    topic_id BIGINT NOT NULL,
    reporter_id BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    reviewed_at DATETIME(6) NULL,
    PRIMARY KEY (topic_id, reporter_id),
    FOREIGN KEY (reporter_id) REFERENCES accounts(id) ON DELETE CASCADE,
    FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE CASCADE
);
ALTER TABLE prayer_feed_topics ADD COLUMN reported_at DATETIME(6) NULL,
    ADD COLUMN report_version BIGINT NOT NULL DEFAULT 0;
