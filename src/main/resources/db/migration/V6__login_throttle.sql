CREATE TABLE auth_throttle (
 identifier_hash CHAR(64) PRIMARY KEY,
 failures INT NOT NULL DEFAULT 0,
 window_started_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 locked_until DATETIME(6) NULL
) ENGINE=InnoDB;
