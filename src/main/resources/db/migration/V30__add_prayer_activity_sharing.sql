CREATE TABLE prayer_activity_settings (
    account_id BIGINT PRIMARY KEY,
    goal_minutes INT NOT NULL DEFAULT 0,
    utc_offset_minutes INT NOT NULL DEFAULT 540,
    share_calendar BOOLEAN NOT NULL DEFAULT FALSE,
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);
CREATE TABLE prayer_goal_recipients (
    account_id BIGINT NOT NULL,
    recipient_id BIGINT NOT NULL,
    PRIMARY KEY (account_id, recipient_id),
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE,
    FOREIGN KEY (recipient_id) REFERENCES accounts(id) ON DELETE CASCADE
);
CREATE TABLE prayer_goal_events (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    account_id BIGINT NOT NULL,
    goal_day DATE NOT NULL,
    goal_minutes INT NOT NULL,
    UNIQUE (account_id, goal_day),
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);
ALTER TABLE prayer_notifications ADD COLUMN goal_event_id BIGINT,
    ADD FOREIGN KEY (goal_event_id) REFERENCES prayer_goal_events(id) ON DELETE CASCADE;
