-- Independent of accounts so replacements and account deletion can be retried.
CREATE TABLE avatar_objects (
    version CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    created_at DATETIME(6) NOT NULL,
    INDEX (created_at)
);
ALTER TABLE accounts ADD INDEX account_avatar_version (avatar_version);
