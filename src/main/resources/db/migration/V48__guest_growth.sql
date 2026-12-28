CREATE TABLE growth_guest (
    visitor BINARY(32) NOT NULL,
    day_key DATE NOT NULL,
    first_seen DATETIME(6) NOT NULL,
    converted BINARY(32) NULL UNIQUE,
    PRIMARY KEY (visitor, day_key),
    INDEX guest_window(first_seen)
);
