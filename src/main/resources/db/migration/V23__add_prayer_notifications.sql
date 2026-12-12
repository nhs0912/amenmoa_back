CREATE TABLE prayer_notifications (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    account_id BIGINT NOT NULL,
    kind VARCHAR(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    target_id BIGINT NOT NULL,
    group_id BIGINT,
    topic_id BIGINT,
    comment_id BIGINT,
    room_id BIGINT,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    read_at DATETIME(6),
    UNIQUE (account_id, kind, target_id),
    INDEX (account_id, id),
    INDEX (account_id, read_at, id),
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE,
    FOREIGN KEY (group_id) REFERENCES prayer_groups(id) ON DELETE CASCADE,
    FOREIGN KEY (topic_id) REFERENCES prayer_feed_topics(id) ON DELETE CASCADE,
    FOREIGN KEY (comment_id) REFERENCES prayer_topic_comments(id) ON DELETE CASCADE,
    FOREIGN KEY (room_id) REFERENCES prayer_rooms(id) ON DELETE CASCADE
);

CREATE TABLE prayer_notification_preferences (
    account_id BIGINT NOT NULL PRIMARY KEY,
    group_invite BOOLEAN NOT NULL,
    comments BOOLEAN NOT NULL,
    room_start BOOLEAN NOT NULL,
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);

CREATE TABLE prayer_notification_deliveries (
    notification_id BIGINT NOT NULL,
    endpoint_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    retry_after DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    PRIMARY KEY (notification_id, endpoint_hash),
    INDEX (retry_after),
    INDEX (expires_at),
    FOREIGN KEY (notification_id) REFERENCES prayer_notifications(id) ON DELETE CASCADE,
    FOREIGN KEY (endpoint_hash) REFERENCES web_push_subscriptions(endpoint_hash) ON DELETE CASCADE
);

ALTER TABLE prayer_rooms
    ADD COLUMN notification_due_at DATETIME(6),
    ADD COLUMN start_notified BOOLEAN NOT NULL DEFAULT FALSE,
    ADD INDEX (notification_due_at);

-- Keep existing unanswered invitations in the new inbox without repeating old pushes.
INSERT INTO prayer_notifications (account_id, kind, target_id, group_id, created_at)
SELECT i.account_id, 'GROUP_INVITE', i.group_id, i.group_id, i.created_at
FROM prayer_group_invitations i
WHERE i.decision IS NULL
  AND NOT EXISTS (
    SELECT 1 FROM prayer_group_members m WHERE m.group_id = i.group_id AND m.account_id = i.account_id
  )
ORDER BY i.created_at, i.group_id;

UPDATE prayer_rooms SET notification_due_at = starts_at
WHERE restricted AND starts_at >= UTC_TIMESTAMP(6);
