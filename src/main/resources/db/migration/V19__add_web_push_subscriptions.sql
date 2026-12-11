CREATE TABLE web_push_key (
    id INT PRIMARY KEY,
    public_key VARCHAR(128) NOT NULL,
    private_key VARCHAR(256) NOT NULL
);

CREATE TABLE web_push_subscriptions (
    endpoint_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    account_id BIGINT NOT NULL,
    endpoint VARCHAR(2048) CHARACTER SET ascii NOT NULL,
    delivered_through DATETIME(6) NOT NULL,
    retry_after DATETIME(6) NOT NULL,
    INDEX (account_id),
    INDEX (retry_after),
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);
