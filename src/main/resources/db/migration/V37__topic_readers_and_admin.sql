CREATE TABLE prayer_topic_readers (
    topic_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    PRIMARY KEY (topic_id, account_id),
    FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE CASCADE,
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);

UPDATE accounts SET role = 'ADMIN'
WHERE supabase_user_id = 'b1330ec1-8946-4c9d-b9d6-d6fdd9dacabe'
  AND withdrawal_requested_at IS NULL;
