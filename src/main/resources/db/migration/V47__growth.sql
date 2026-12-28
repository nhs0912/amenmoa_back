CREATE TABLE growth_visits (
    visitor BINARY(32) NOT NULL,
    day_key DATE NOT NULL,
    first_seen DATETIME(6) NOT NULL,
    converted BINARY(32) NULL UNIQUE,
    PRIMARY KEY (visitor, day_key),
    INDEX growth_window(first_seen)
);
CREATE TABLE growth_counts (
    day_key DATE NOT NULL,
    event_name VARCHAR(32) NOT NULL,
    hits BIGINT NOT NULL DEFAULT 1,
    PRIMARY KEY (day_key,event_name)
);
