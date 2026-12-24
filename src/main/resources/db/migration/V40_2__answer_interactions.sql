CREATE TABLE prayer_answer_reactions (
    answer_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    reaction VARCHAR(12) CHARACTER SET ascii NOT NULL,
    PRIMARY KEY (answer_id, account_id),
    INDEX (answer_id, reaction),
    FOREIGN KEY (answer_id) REFERENCES prayer_topic_answers(id) ON DELETE CASCADE,
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);

ALTER TABLE prayer_topic_comments
    ADD COLUMN answer_id BIGINT NULL,
    ADD INDEX answer_thread (topic_id, answer_id, id),
    ADD FOREIGN KEY (answer_id) REFERENCES prayer_topic_answers(id) ON DELETE CASCADE;
