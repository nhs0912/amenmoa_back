CREATE TABLE prayer_follows (
    follower_id BIGINT NOT NULL,
    followed_id BIGINT NOT NULL,
    PRIMARY KEY (follower_id, followed_id),
    FOREIGN KEY (follower_id) REFERENCES accounts(id) ON DELETE CASCADE,
    FOREIGN KEY (followed_id) REFERENCES accounts(id) ON DELETE CASCADE
);

CREATE TABLE prayer_groups (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    owner_id BIGINT NOT NULL,
    name VARCHAR(60) NOT NULL,
    invite_code CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    UNIQUE (owner_id, request_id),
    FOREIGN KEY (owner_id) REFERENCES accounts(id) ON DELETE CASCADE
) DEFAULT CHARACTER SET utf8mb4;

CREATE TABLE prayer_group_members (
    account_id BIGINT NOT NULL,
    group_id BIGINT NOT NULL,
    PRIMARY KEY (account_id, group_id),
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE,
    FOREIGN KEY (group_id) REFERENCES prayer_groups(id) ON DELETE CASCADE
);

CREATE TABLE prayer_feed_topics (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    author_id BIGINT NOT NULL,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    visibility VARCHAR(12) NOT NULL,
    group_id BIGINT NULL,
    title VARCHAR(120) NOT NULL,
    body TEXT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    UNIQUE (author_id, request_id),
    FOREIGN KEY (author_id) REFERENCES accounts(id) ON DELETE CASCADE,
    FOREIGN KEY (group_id) REFERENCES prayer_groups(id) ON DELETE CASCADE,
    CHECK ((visibility = 'GROUP' AND group_id IS NOT NULL) OR
           (visibility IN ('PRIVATE', 'FOLLOWERS') AND group_id IS NULL))
) DEFAULT CHARACTER SET utf8mb4;
