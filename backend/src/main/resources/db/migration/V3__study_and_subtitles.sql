CREATE TABLE subtitle_track (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  video_id BIGINT NOT NULL,
  title VARCHAR(240) NOT NULL,
  native_language VARCHAR(64) NOT NULL,
  learning_language VARCHAR(64) NOT NULL,
  source VARCHAR(16) NOT NULL,
  status VARCHAR(16) NOT NULL,
  task_id BIGINT NULL,
  parent_track_id BIGINT NULL,
  revision BIGINT NOT NULL DEFAULT 1,
  metadata_json JSON NOT NULL,
  created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  FOREIGN KEY (video_id) REFERENCES video(id) ON DELETE CASCADE,
  INDEX subtitle_track_video_status (video_id, status, id),
  INDEX subtitle_track_task (task_id)
);

CREATE TABLE subtitle_segment (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  track_id BIGINT NOT NULL,
  external_segment_key VARCHAR(160) COLLATE utf8mb4_bin NOT NULL,
  start_ms BIGINT NOT NULL,
  end_ms BIGINT NOT NULL,
  learning_text TEXT NOT NULL,
  native_text TEXT NOT NULL,
  status VARCHAR(16) NOT NULL,
  revision BIGINT NOT NULL,
  sources_json JSON NOT NULL,
  metadata_json JSON NOT NULL,
  FOREIGN KEY (track_id) REFERENCES subtitle_track(id) ON DELETE CASCADE,
  UNIQUE KEY uq_subtitle_segment_key (track_id, external_segment_key),
  INDEX subtitle_segment_time (track_id, start_ms, id),
  CHECK (start_ms >= 0 AND end_ms > start_ms)
);

CREATE TABLE study_progress (
  user_id BIGINT NOT NULL,
  video_id BIGINT NOT NULL,
  position_ms BIGINT NOT NULL DEFAULT 0,
  playback_rate DECIMAL(4,2) NOT NULL DEFAULT 1,
  volume DECIMAL(4,3) NOT NULL DEFAULT 1,
  active_track_id BIGINT NULL,
  last_studied_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  completed BOOLEAN NOT NULL DEFAULT FALSE,
  PRIMARY KEY (user_id, video_id),
  FOREIGN KEY (video_id) REFERENCES video(id) ON DELETE CASCADE,
  FOREIGN KEY (active_track_id) REFERENCES subtitle_track(id) ON DELETE SET NULL,
  INDEX study_recent (user_id, last_studied_at)
);

CREATE TABLE study_note (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  video_id BIGINT NOT NULL,
  position_ms BIGINT NOT NULL,
  content TEXT NOT NULL,
  created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  FOREIGN KEY (video_id) REFERENCES video(id) ON DELETE CASCADE,
  INDEX study_note_video (user_id, video_id, position_ms)
);

ALTER TABLE video ADD COLUMN corpus_track_id BIGINT NULL;
