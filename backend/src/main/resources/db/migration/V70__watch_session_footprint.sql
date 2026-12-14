CREATE TABLE view_footprint (
  user_id BIGINT UNSIGNED NOT NULL,
  target_kind VARCHAR(16) NOT NULL,
  target_id BIGINT UNSIGNED NOT NULL,
  last_viewed_at DATETIME(3) NOT NULL,
  PRIMARY KEY (user_id, target_kind, target_id),
  KEY ix_footprint_recent (user_id, target_kind, last_viewed_at, target_id),
  CONSTRAINT ck_footprint_watch CHECK (target_kind = 'WATCH'),
  CONSTRAINT fk_footprint_owner FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE,
  CONSTRAINT fk_footprint_watch FOREIGN KEY (target_id) REFERENCES simulation_session(id) ON DELETE CASCADE
) ENGINE=InnoDB;
