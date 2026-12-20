CREATE TABLE IF NOT EXISTS study_dictation (
  track_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  track_revision BIGINT NOT NULL,
  level_code VARCHAR(80) NOT NULL,
  mode_code VARCHAR(12) NOT NULL,
  payload MEDIUMTEXT NOT NULL,
  used_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (track_id,user_id,track_revision,level_code,mode_code),
  FOREIGN KEY (track_id) REFERENCES subtitle_track(id) ON DELETE CASCADE
);
