CREATE TABLE prayer_room_waiting (
    room_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    session_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    greeting VARCHAR(8) CHARACTER SET ascii,
    expires_at DATETIME(6) NOT NULL,
    PRIMARY KEY (room_id, account_id, session_id),
    INDEX (expires_at),
    FOREIGN KEY (room_id) REFERENCES prayer_rooms(id) ON DELETE CASCADE,
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);
