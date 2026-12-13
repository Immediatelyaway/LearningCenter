CREATE TABLE review_item (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  user_word_id BIGINT NULL,
  context_id BIGINT NULL,
  source_video_id BIGINT NULL,
  item_key VARCHAR(120) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  snapshot_json JSON NOT NULL,
  scheduler_version VARCHAR(30) NOT NULL,
  state_json JSON NOT NULL,
  due_at TIMESTAMP(3) NOT NULL,
  last_reviewed_at TIMESTAMP(3) NULL,
  status VARCHAR(12) NOT NULL DEFAULT 'ACTIVE',
  revision BIGINT NOT NULL DEFAULT 1,
  created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  UNIQUE KEY review_item_identity (user_id,item_key),
  INDEX review_due (user_id,status,due_at,id),
  INDEX review_video (user_id,source_video_id),
  FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE,
  FOREIGN KEY (user_word_id) REFERENCES user_word(id) ON DELETE SET NULL,
  FOREIGN KEY (context_id) REFERENCES user_word_context(id) ON DELETE SET NULL
);

CREATE TABLE review_event (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  review_item_id BIGINT NOT NULL,
  rating VARCHAR(12) NOT NULL,
  reviewed_at TIMESTAMP(3) NOT NULL,
  idempotency_key VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  item_revision BIGINT NOT NULL,
  previous_state_json JSON NOT NULL,
  next_state_json JSON NOT NULL,
  next_due_at TIMESTAMP(3) NOT NULL,
  UNIQUE KEY review_event_idempotent (user_id,idempotency_key),
  INDEX review_chronology (user_id,reviewed_at,id),
  FOREIGN KEY (review_item_id) REFERENCES review_item(id) ON DELETE CASCADE
);
