CREATE TABLE volunteer_membership (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  user_id BIGINT UNSIGNED NOT NULL,
  status VARCHAR(16) NOT NULL,
  row_version BIGINT NOT NULL,
  changed_by BIGINT UNSIGNED NOT NULL,
  changed_at DATETIME(3) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uq_volunteer_user (user_id),
  FOREIGN KEY (user_id) REFERENCES sys_user(id),
  FOREIGN KEY (changed_by) REFERENCES sys_user(id),
  CHECK (status IN ('ACTIVE', 'SUSPENDED')),
  CHECK (row_version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE audit_event (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  actor_id BIGINT UNSIGNED,
  actor_kind VARCHAR(16) NOT NULL,
  action VARCHAR(64) NOT NULL,
  object_ref VARCHAR(128) NOT NULL,
  before_ref VARCHAR(128) NOT NULL,
  after_ref VARCHAR(128) NOT NULL,
  reason TEXT NOT NULL,
  request_id VARCHAR(64) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  KEY ix_audit_object (object_ref, created_at),
  KEY ix_audit_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
