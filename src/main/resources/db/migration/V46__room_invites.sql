CREATE TABLE prayer_room_links (
    room_id BIGINT PRIMARY KEY,
    token_hash BINARY(32) NOT NULL UNIQUE,
    expires_at DATETIME(6) NOT NULL,
    FOREIGN KEY (room_id) REFERENCES prayer_rooms(id) ON DELETE CASCADE
);

CREATE TABLE prayer_room_link_visitors (
    room_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    PRIMARY KEY (room_id, account_id),
    FOREIGN KEY (room_id) REFERENCES prayer_room_links(room_id) ON DELETE CASCADE,
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);
