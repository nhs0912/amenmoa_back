CREATE TABLE prayer_records (
    account_id BIGINT NOT NULL,
    entry_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    title TEXT NULL,
    seconds INT NULL,
    prayed_at DATETIME(6) NULL,
    note MEDIUMTEXT NULL,
    kind VARCHAR(64) NULL,
    deleted_at DATETIME(6) NULL,
    PRIMARY KEY (account_id, entry_id),
    INDEX prayer_records_timeline (account_id, deleted_at, prayed_at, entry_id),
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE,
    CHECK (
        (deleted_at IS NULL AND title IS NOT NULL AND seconds IS NOT NULL AND seconds >= 0
            AND prayed_at IS NOT NULL AND note IS NOT NULL AND kind IS NOT NULL)
        OR
        (deleted_at IS NOT NULL AND title IS NULL AND seconds IS NULL
            AND prayed_at IS NULL AND note IS NULL AND kind IS NULL)
    )
) DEFAULT CHARACTER SET utf8mb4;
