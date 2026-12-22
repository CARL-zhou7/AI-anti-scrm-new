CREATE TABLE im_rtc_disclosure (
  user_id BIGINT UNSIGNED NOT NULL PRIMARY KEY,
  policy_version VARCHAR(32) NOT NULL,
  acknowledged_at DATETIME(3) NOT NULL,
  FOREIGN KEY (user_id) REFERENCES sys_user(id)
);

CREATE TABLE im_call (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  dialog_id BIGINT NOT NULL,
  caller_id BIGINT UNSIGNED NOT NULL,
  callee_id BIGINT UNSIGNED NOT NULL,
  room_key CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
  rtc_app_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  status VARCHAR(12) NOT NULL,
  version INT UNSIGNED NOT NULL DEFAULT 1,
  dialed_at DATETIME(3) NOT NULL,
  accepted_at DATETIME(3),
  connected_at DATETIME(3),
  ended_at DATETIME(3),
  end_reason VARCHAR(32),
  media_revoked BOOLEAN NOT NULL DEFAULT FALSE,
  missing_since DATETIME(3),
  last_observed_at DATETIME(3),
  close_after DATETIME(3),
  KEY ix_im_call_caller (caller_id, id),
  KEY ix_im_call_callee (callee_id, id),
  KEY ix_im_call_status (status, id),
  KEY ix_im_call_close (close_after, id),
  FOREIGN KEY (dialog_id, caller_id) REFERENCES im_dialog_member(dialog_id, user_id),
  FOREIGN KEY (dialog_id, callee_id) REFERENCES im_dialog_member(dialog_id, user_id),
  CHECK (caller_id <> callee_id),
  CHECK (status IN ('RINGING','CONNECTING','ACTIVE','ENDED','CANCELED','REJECTED','MISSED','BUSY','FAILED'))
);

CREATE TABLE im_call_member (
  call_id BIGINT NOT NULL,
  user_id BIGINT UNSIGNED NOT NULL,
  rtc_uid CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
  device_hash BINARY(32),
  session_hash BINARY(32),
  occupied_user_id BIGINT UNSIGNED UNIQUE,
  audio_ready BOOLEAN NOT NULL DEFAULT FALSE,
  issued_until DATETIME(3),
  PRIMARY KEY (call_id, user_id),
  FOREIGN KEY (call_id) REFERENCES im_call(id),
  FOREIGN KEY (user_id) REFERENCES sys_user(id),
  CHECK (occupied_user_id IS NULL OR occupied_user_id = user_id)
);

ALTER TABLE im_message
  ADD COLUMN call_id BIGINT,
  ADD UNIQUE KEY uq_im_message_call (call_id),
  ADD CONSTRAINT fk_im_message_call FOREIGN KEY (call_id) REFERENCES im_call(id),
  DROP CHECK ck_im_message_payload,
  ADD CONSTRAINT ck_im_message_call_payload CHECK (
    (kind='TEXT' AND text IS NOT NULL AND duration_ms IS NULL AND call_id IS NULL)
    OR (kind='VOICE' AND text IS NULL AND duration_ms IS NOT NULL AND duration_ms BETWEEN 1 AND 60000 AND call_id IS NULL)
    OR (kind='CALL' AND text IS NULL AND duration_ms IS NULL AND call_id IS NOT NULL)
    OR (kind='DELETED' AND text IS NULL AND duration_ms IS NULL AND call_id IS NULL)
  );
