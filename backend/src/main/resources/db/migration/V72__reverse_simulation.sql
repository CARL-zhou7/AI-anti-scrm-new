ALTER TABLE simulation_session
  ADD COLUMN mode VARCHAR(8) NOT NULL DEFAULT 'WATCH',
  DROP CHECK ck_session_round_no,
  DROP CHECK ck_session_minimum_rounds,
  ADD CONSTRAINT ck_session_mode CHECK (mode IN ('WATCH','REVERSE')),
  ADD CONSTRAINT ck_session_round_no CHECK (
    current_round_no BETWEEN 0 AND IF(mode = 'REVERSE', 25, 20)
  ),
  ADD CONSTRAINT ck_session_minimum_rounds CHECK (
    status <> 'FINISHED'
    OR (outcome_code IN ('SCAMMER_WIN','VICTIM_WIN') AND (
      (mode = 'WATCH' AND current_round_no = 15)
      OR (mode = 'REVERSE' AND current_round_no BETWEEN 1 AND 25)))
    OR (mode = 'WATCH' AND outcome_code IN
      ('GOAL_ACHIEVED','LOSS_STOPPED','NOT_DEFRAUDED','UNDETERMINED','DEFRAUDED','IDENTIFIED','LIMIT_REACHED')
      AND current_round_no BETWEEN 1 AND 20)
  );

ALTER TABLE simulation_round
  ADD COLUMN input_request_key CHAR(36) NULL,
  ADD COLUMN reverse_input_started BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN reverse_hint_claimed BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN reverse_hint_at DATETIME(3) NULL,
  ADD COLUMN reverse_ending VARCHAR(12) NULL,
  ADD UNIQUE KEY uq_reverse_input_request (session_id, input_request_key),
  DROP CHECK ck_round_no,
  DROP CHECK ck_round_phase,
  DROP CHECK ck_round_presented,
  ADD CONSTRAINT ck_round_no CHECK (round_no BETWEEN 1 AND 25),
  ADD CONSTRAINT ck_round_phase CHECK (phase IN ('WAITING_USER_INPUT','SCAMMER_GENERATING','SCAMMER_REVIEW',
    'SCAMMER_PRESENTING','VICTIM_GENERATING','VICTIM_PRESENTING','ANALYZING','ANALYSIS_PRESENTING','COMPLETE')),
  ADD CONSTRAINT ck_reverse_ending CHECK (reverse_ending IN ('CONTINUE','PRE_CLOSE','END')),
  ADD CONSTRAINT ck_round_presented CHECK (
    (analysis_presented_at IS NULL AND reading_until IS NULL AND phase <> 'COMPLETE')
    OR (analysis_presented_at IS NOT NULL AND analysis_saved_at IS NOT NULL AND phase = 'COMPLETE'
      AND reading_until IS NOT NULL AND reading_until >= analysis_presented_at
      AND (input_request_key IS NOT NULL OR reading_until <= analysis_presented_at + INTERVAL 305 SECOND)));

ALTER TABLE simulation_trust_event
  DROP CHECK ck_trust_round,
  ADD CONSTRAINT ck_trust_round CHECK (round_no BETWEEN 1 AND 25);
