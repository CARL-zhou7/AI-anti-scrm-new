CREATE TABLE im_consent (
  user_id BIGINT UNSIGNED NOT NULL,
  version BIGINT UNSIGNED NOT NULL,
  policy_version VARCHAR(40) NOT NULL,
  recording BOOLEAN NOT NULL,
  transcription BOOLEAN NOT NULL,
  analysis BOOLEAN NOT NULL,
  granted_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (user_id, version),
  FOREIGN KEY (user_id) REFERENCES sys_user(id)
);

CREATE TABLE im_dialog (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  low_user_id BIGINT UNSIGNED NOT NULL,
  high_user_id BIGINT UNSIGNED NOT NULL,
  status VARCHAR(10) NOT NULL DEFAULT 'NONE',
  request_no BIGINT NOT NULL DEFAULT 0,
  last_seq BIGINT UNSIGNED NOT NULL DEFAULT 0,
  UNIQUE KEY uq_im_pair (low_user_id, high_user_id),
  FOREIGN KEY (low_user_id) REFERENCES sys_user(id),
  FOREIGN KEY (high_user_id) REFERENCES sys_user(id),
  CHECK (low_user_id < high_user_id),
  CHECK (status IN ('NONE', 'PENDING', 'ACTIVE'))
);

CREATE TABLE im_friend_request (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  dialog_id BIGINT NOT NULL,
  request_no BIGINT NOT NULL,
  applicant_id BIGINT UNSIGNED NOT NULL,
  recipient_id BIGINT UNSIGNED NOT NULL,
  status VARCHAR(10) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  decided_at DATETIME(3),
  UNIQUE KEY uq_im_request (dialog_id, request_no),
  KEY ix_im_request_recipient (recipient_id, id),
  KEY ix_im_request_applicant (applicant_id, id),
  FOREIGN KEY (dialog_id) REFERENCES im_dialog(id),
  FOREIGN KEY (applicant_id) REFERENCES sys_user(id),
  FOREIGN KEY (recipient_id) REFERENCES sys_user(id),
  CHECK (status IN ('PENDING', 'ACCEPTED', 'REJECTED'))
);

CREATE TABLE im_dialog_member (
  dialog_id BIGINT NOT NULL,
  user_id BIGINT UNSIGNED NOT NULL,
  read_seq BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (dialog_id, user_id),
  KEY ix_im_member_user (user_id, dialog_id),
  FOREIGN KEY (dialog_id) REFERENCES im_dialog(id),
  FOREIGN KEY (user_id) REFERENCES sys_user(id)
);

CREATE TABLE im_message (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  dialog_id BIGINT NOT NULL,
  seq BIGINT UNSIGNED NOT NULL,
  author_id BIGINT UNSIGNED NOT NULL,
  kind VARCHAR(10) NOT NULL,
  text VARCHAR(2000),
  duration_ms INT,
  sent_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  UNIQUE KEY uq_im_message_seq (dialog_id, seq),
  KEY ix_im_message_time (dialog_id, sent_at, seq),
  FOREIGN KEY (dialog_id, author_id) REFERENCES im_dialog_member(dialog_id, user_id),
  CONSTRAINT ck_im_message_payload CHECK (
    (kind = 'TEXT' AND text IS NOT NULL AND duration_ms IS NULL)
    OR (kind = 'VOICE' AND text IS NULL AND duration_ms IS NOT NULL AND duration_ms BETWEEN 1 AND 60000)
    OR (kind = 'DELETED' AND text IS NULL AND duration_ms IS NULL)
  )
) DEFAULT CHARSET=utf8mb4;

CREATE TABLE im_voice_audio (
  message_id BIGINT NOT NULL PRIMARY KEY,
  wav MEDIUMBLOB NOT NULL,
  FOREIGN KEY (message_id) REFERENCES im_message(id) ON DELETE CASCADE
);

CREATE TABLE im_message_hidden (
  user_id BIGINT UNSIGNED NOT NULL,
  message_id BIGINT NOT NULL,
  PRIMARY KEY (user_id, message_id),
  FOREIGN KEY (user_id) REFERENCES sys_user(id),
  FOREIGN KEY (message_id) REFERENCES im_message(id) ON DELETE CASCADE
);

CREATE TABLE im_request_receipt (
  actor_id BIGINT UNSIGNED NOT NULL,
  operation VARCHAR(24) NOT NULL,
  scope_id BIGINT NOT NULL,
  request_key BINARY(16) NOT NULL,
  fingerprint BINARY(32) NOT NULL,
  resource_id BIGINT NOT NULL,
  PRIMARY KEY (actor_id, operation, scope_id, request_key),
  FOREIGN KEY (actor_id) REFERENCES sys_user(id)
);
