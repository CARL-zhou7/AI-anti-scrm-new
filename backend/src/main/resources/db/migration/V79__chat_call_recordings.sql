CREATE TABLE im_call_recording (
  call_id BIGINT NOT NULL PRIMARY KEY,
  task_id CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
  status VARCHAR(16) NOT NULL DEFAULT 'OFF',
  policy_version VARCHAR(40) NOT NULL,
  requested_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  started_at DATETIME(3),
  stopped_at DATETIME(3),
  finalized_at DATETIME(3),
  expires_at DATETIME(3) NOT NULL,
  stop_confirmed BOOLEAN NOT NULL DEFAULT FALSE,
  error_code VARCHAR(64),
  FOREIGN KEY (call_id) REFERENCES im_call(id)
);

ALTER TABLE im_call_member ADD COLUMN recording_agreed BOOLEAN;

CREATE TABLE im_call_slice (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  call_id BIGINT NOT NULL,
  speaker_id BIGINT UNSIGNED NOT NULL,
  object_key VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  start_ms INT UNSIGNED NOT NULL,
  duration_ms INT UNSIGNED NOT NULL,
  trim_start_ms INT UNSIGNED NOT NULL DEFAULT 0,
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
  audio MEDIUMBLOB,
  text TEXT,
  generation INT NOT NULL DEFAULT 1,
  error_code VARCHAR(64),
  UNIQUE (call_id,speaker_id,start_ms),
  FOREIGN KEY (call_id,speaker_id) REFERENCES im_call_member(call_id,user_id)
) DEFAULT CHARSET=utf8mb4;

CREATE TABLE im_rtc_callback (
  event_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
  received_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

ALTER TABLE ca_analysis ADD COLUMN call_id BIGINT,
  ADD CONSTRAINT fk_ca_call FOREIGN KEY (call_id) REFERENCES im_call(id);

CREATE TABLE ca_call_input (
  analysis_id BIGINT NOT NULL,
  slice_id BIGINT NOT NULL,
  PRIMARY KEY (analysis_id,slice_id),
  FOREIGN KEY (analysis_id) REFERENCES ca_analysis(id) ON DELETE CASCADE,
  FOREIGN KEY (slice_id) REFERENCES im_call_slice(id)
);
