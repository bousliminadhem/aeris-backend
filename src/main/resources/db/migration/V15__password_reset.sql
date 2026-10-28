-- V15: self-service password reset (dev-mailbox delivery) for the research prototype
CREATE TABLE password_reset(
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  token_hash CHAR(64) NOT NULL UNIQUE,
  expires_at DATETIME(6) NOT NULL,
  used_at DATETIME(6) NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  KEY passwd_reset_user_idx(user_id),
  CONSTRAINT password_reset_user FOREIGN KEY (user_id) REFERENCES app_user(id)
) ENGINE=InnoDB;

CREATE TABLE dev_outbox(
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  recipient VARCHAR(200) NOT NULL,
  subject VARCHAR(200) NOT NULL,
  body MEDIUMTEXT NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  KEY outbox_recipient_idx(recipient,created_at)
) ENGINE=InnoDB;
