CREATE TABLE im_transcript (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  message_id BIGINT NOT NULL UNIQUE,
  generation INT NOT NULL DEFAULT 1,
  status VARCHAR(16) NOT NULL,
  text TEXT,
  error_code VARCHAR(64),
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  FOREIGN KEY (message_id) REFERENCES im_message(id)
) DEFAULT CHARSET=utf8mb4;

CREATE TABLE ca_analysis (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  requester_id BIGINT UNSIGNED NOT NULL,
  dialog_id BIGINT NOT NULL,
  policy_version VARCHAR(40) NOT NULL,
  status VARCHAR(20) NOT NULL,
  version INT NOT NULL DEFAULT 1,
  attempts INT NOT NULL DEFAULT 0,
  partial BOOLEAN NOT NULL DEFAULT FALSE,
  voice BOOLEAN NOT NULL,
  gaps JSON,
  error_code VARCHAR(64),
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  expires_at DATETIME(3) NOT NULL,
  FOREIGN KEY (requester_id) REFERENCES sys_user(id),
  FOREIGN KEY (dialog_id) REFERENCES im_dialog(id),
  KEY ix_ca_analysis_expiry (expires_at)
);

CREATE TABLE ca_input (
  analysis_id BIGINT NOT NULL,
  message_id BIGINT NOT NULL,
  PRIMARY KEY (analysis_id, message_id),
  FOREIGN KEY (analysis_id) REFERENCES ca_analysis(id) ON DELETE CASCADE,
  FOREIGN KEY (message_id) REFERENCES im_message(id)
);

CREATE TABLE ca_report (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  analysis_id BIGINT NOT NULL,
  recipient_id BIGINT UNSIGNED NOT NULL,
  dedup_key CHAR(64) NOT NULL,
  result JSON NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  expires_at DATETIME(3) NOT NULL,
  UNIQUE (recipient_id, dedup_key),
  KEY ix_ca_report_expiry (expires_at),
  FOREIGN KEY (analysis_id) REFERENCES ca_analysis(id) ON DELETE CASCADE,
  FOREIGN KEY (recipient_id) REFERENCES sys_user(id)
);

CREATE TABLE im_notice (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  recipient_id BIGINT UNSIGNED NOT NULL,
  analysis_id BIGINT NOT NULL,
  report_id BIGINT,
  kind VARCHAR(16) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  read_at DATETIME(3),
  UNIQUE (recipient_id, analysis_id),
  KEY ix_im_notice_recipient (recipient_id, id),
  FOREIGN KEY (recipient_id) REFERENCES sys_user(id),
  FOREIGN KEY (analysis_id) REFERENCES ca_analysis(id) ON DELETE CASCADE,
  FOREIGN KEY (report_id) REFERENCES ca_report(id) ON DELETE CASCADE
);

CREATE TABLE ca_knowledge (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  knowledge_key VARCHAR(64) NOT NULL,
  version VARCHAR(32) NOT NULL,
  use_scope VARCHAR(16) NOT NULL,
  title VARCHAR(160) NOT NULL,
  summary VARCHAR(2000) NOT NULL,
  source_label VARCHAR(160) NOT NULL,
  source_ref VARCHAR(500) NOT NULL,
  risk_type VARCHAR(32) NOT NULL,
  keywords VARCHAR(320) NOT NULL DEFAULT '',
  approved_by BIGINT UNSIGNED,
  approved_at DATETIME(3),
  withdrawn_at DATETIME(3),
  UNIQUE (knowledge_key, version),
  KEY ix_ca_knowledge_risk (risk_type, use_scope, withdrawn_at),
  FOREIGN KEY (approved_by) REFERENCES sys_user(id),
  CHECK (use_scope IN ('EXPLANATION', 'CASE'))
) DEFAULT CHARSET=utf8mb4;
