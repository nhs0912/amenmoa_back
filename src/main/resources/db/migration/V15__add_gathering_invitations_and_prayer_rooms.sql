ALTER TABLE prayer_groups
    ADD COLUMN is_public BOOLEAN NOT NULL DEFAULT FALSE,
    ADD INDEX idx_prayer_groups_public (is_public, id);

CREATE TABLE prayer_group_invitations (
    group_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    decision VARCHAR(8),
    PRIMARY KEY (group_id, account_id),
    INDEX idx_prayer_group_invitations_inbox (account_id, decision, created_at),
    FOREIGN KEY (group_id) REFERENCES prayer_groups(id) ON DELETE CASCADE,
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE,
    CHECK (decision IN ('ACCEPTED', 'DECLINED'))
);

CREATE TABLE prayer_group_announcements (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    body VARCHAR(1000) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE (group_id, request_id),
    INDEX (group_id, id),
    FOREIGN KEY (group_id) REFERENCES prayer_groups(id) ON DELETE CASCADE
) DEFAULT CHARACTER SET utf8mb4;

CREATE TABLE prayer_rooms (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    owner_id BIGINT NOT NULL,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    title VARCHAR(80) NOT NULL,
    goal_minutes INT,
    restricted BOOLEAN NOT NULL,
    starts_at DATETIME(6),
    ends_at DATETIME(6),
    UNIQUE (owner_id, request_id),
    FOREIGN KEY (owner_id) REFERENCES accounts(id) ON DELETE CASCADE,
    CHECK (goal_minutes BETWEEN 1 AND 1440),
    CHECK (starts_at IS NULL OR ends_at IS NULL OR starts_at < ends_at)
) DEFAULT CHARACTER SET utf8mb4;

CREATE TABLE prayer_room_groups (
    room_id BIGINT NOT NULL,
    group_id BIGINT NOT NULL,
    PRIMARY KEY (room_id, group_id),
    FOREIGN KEY (room_id) REFERENCES prayer_rooms(id) ON DELETE CASCADE,
    FOREIGN KEY (group_id) REFERENCES prayer_groups(id) ON DELETE CASCADE
);

CREATE TABLE prayer_room_guests (
    room_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    PRIMARY KEY (room_id, account_id),
    FOREIGN KEY (room_id) REFERENCES prayer_rooms(id) ON DELETE CASCADE,
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);

CREATE TABLE prayer_room_presence (
    room_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    session_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    PRIMARY KEY (room_id, account_id, session_id),
    INDEX (expires_at),
    FOREIGN KEY (room_id) REFERENCES prayer_rooms(id) ON DELETE CASCADE,
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);
