ALTER TABLE prayer_activity_settings ALTER COLUMN share_calendar SET DEFAULT TRUE;
UPDATE prayer_activity_settings SET share_calendar = TRUE;

CREATE TABLE prayer_daily_goals (
    account_id BIGINT NOT NULL,
    effective_day DATE NOT NULL,
    goal_minutes INT NOT NULL,
    PRIMARY KEY (account_id, effective_day),
    FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);

INSERT INTO prayer_daily_goals (account_id, effective_day, goal_minutes)
SELECT account_id, DATE(TIMESTAMPADD(MINUTE, utc_offset_minutes, UTC_TIMESTAMP())), goal_minutes
FROM prayer_activity_settings WHERE goal_minutes > 0;
