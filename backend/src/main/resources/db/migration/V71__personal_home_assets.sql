ALTER TABLE simulation_session
  ADD COLUMN deleted_at DATETIME(3),
  ADD COLUMN purge_at DATETIME(3),
  ADD COLUMN deletion_batch VARCHAR(64),
  ADD COLUMN delete_origin VARCHAR(16),
  ADD KEY ix_session_trash (user_id, deleted_at, purge_at),
  ADD KEY ix_session_purge (purge_at, id);

ALTER TABLE video_share ADD COLUMN expires_at DATETIME(3);

CREATE TABLE video_favorite (
  user_id BIGINT UNSIGNED NOT NULL,
  target_id BIGINT UNSIGNED NOT NULL,
  share_id BIGINT UNSIGNED,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (user_id, target_id),
  KEY ix_favorite_recent (user_id, created_at, target_id),
  FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE,
  FOREIGN KEY (target_id) REFERENCES teaching_video(id) ON DELETE CASCADE,
  FOREIGN KEY (share_id) REFERENCES video_share(id) ON DELETE CASCADE
) ENGINE=InnoDB;

ALTER TABLE view_footprint
  DROP FOREIGN KEY fk_footprint_watch,
  DROP CHECK ck_footprint_watch,
  ADD COLUMN share_id BIGINT UNSIGNED,
  ADD CONSTRAINT ck_footprint_kind CHECK (target_kind IN ('WATCH', 'VIDEO')),
  ADD FOREIGN KEY (share_id) REFERENCES video_share(id) ON DELETE CASCADE;

-- Older video deletes removed the files immediately. Keep those rows hidden and
-- bring their purge deadline into the current window; recovery checks the files.
UPDATE teaching_video
SET purge_at = TIMESTAMPADD(HOUR, 168, deleted_at)
WHERE deleted_at IS NOT NULL;

CREATE TABLE personal_restore_receipt (
  user_id BIGINT UNSIGNED NOT NULL,
  target_kind VARCHAR(16) NOT NULL,
  request_key CHAR(36) NOT NULL,
  target_id BIGINT UNSIGNED NOT NULL,
  deleted_at DATETIME(3) NOT NULL,
  restored_at DATETIME(3) NOT NULL,
  PRIMARY KEY (user_id, target_kind, request_key),
  KEY ix_restore_target (target_kind, target_id),
  FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE
) ENGINE=InnoDB;
