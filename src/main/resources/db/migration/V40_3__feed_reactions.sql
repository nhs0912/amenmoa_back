UPDATE prayer_reaction_types SET enabled = TRUE WHERE code = 'PRAY';
INSERT INTO prayer_reaction_types (code, label, emoji, enabled) VALUES ('PRAISE', '감사', '🙌', TRUE);

ALTER TABLE prayer_topic_comment_hearts
    ADD COLUMN reaction_code VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'HEART',
    ADD INDEX comment_reaction (comment_id, reaction_code),
    ADD FOREIGN KEY (reaction_code) REFERENCES prayer_reaction_types(code);
