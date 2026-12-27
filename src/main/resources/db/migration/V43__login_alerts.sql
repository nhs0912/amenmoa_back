ALTER TABLE device_sessions
    ADD installation CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD new_login BOOLEAN NOT NULL DEFAULT FALSE,
    ADD alert_pending BOOLEAN NOT NULL DEFAULT FALSE,
    ADD INDEX ix_pending_login (alert_pending, registered),
    ADD INDEX ix_known_install (subject_id, installation);
ALTER TABLE device_sessions ALTER COLUMN alert_pending SET DEFAULT TRUE;

CREATE TABLE login_alert_delivery (
    device_id BIGINT NOT NULL,
    target VARCHAR(64) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    next_at BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY(device_id, target),
    INDEX ix_login_delivery(next_at),
    FOREIGN KEY(device_id) REFERENCES device_sessions(id) ON DELETE CASCADE
);
