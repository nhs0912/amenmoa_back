CREATE TABLE prayer_reaction_types (
    code VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    label VARCHAR(30) NOT NULL,
    emoji VARCHAR(16) NOT NULL,
    enabled BOOLEAN NOT NULL
) DEFAULT CHARACTER SET utf8mb4;

INSERT INTO prayer_reaction_types (code, label, emoji, enabled) VALUES
    ('HEART', '좋아요', '❤️', TRUE),
    ('PRAY', '기도할게요', '🙏', FALSE),
    ('BLESS', '축복합니다', '🙌', FALSE),
    ('SAD', '슬퍼요', '😢', FALSE),
    ('ANGRY', '화나요', '😠', FALSE);

CREATE TABLE prayer_topic_reactions (
    topic_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    reaction_code VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (topic_id, account_id),
    KEY (topic_id, reaction_code),
    FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE CASCADE,
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE,
    FOREIGN KEY (reaction_code) REFERENCES prayer_reaction_types(code)
);

CREATE TABLE prayer_topic_comments (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    topic_id BIGINT NOT NULL,
    author_id BIGINT NOT NULL,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    body VARCHAR(1000) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE (topic_id, author_id, request_id),
    KEY (topic_id, id),
    FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE CASCADE,
    FOREIGN KEY (author_id) REFERENCES accounts(id) ON DELETE CASCADE
) DEFAULT CHARACTER SET utf8mb4;

CREATE TABLE prayer_topic_reposts (
    topic_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (topic_id, account_id),
    FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE CASCADE,
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);

CREATE TABLE prayer_topic_bookmarks (
    topic_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    PRIMARY KEY (topic_id, account_id),
    FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE CASCADE,
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);

CREATE TABLE prayer_topic_tags (
    topic_id BIGINT NOT NULL,
    tag_key VARCHAR(64) COLLATE utf8mb4_0900_bin NOT NULL,
    tag_label VARCHAR(30) NOT NULL,
    position SMALLINT NOT NULL,
    PRIMARY KEY (topic_id, tag_key),
    FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE CASCADE
) DEFAULT CHARACTER SET utf8mb4;
