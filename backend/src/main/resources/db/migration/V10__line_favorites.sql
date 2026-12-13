CREATE TABLE favorite_line (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  source_key VARCHAR(120) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  source_video_id BIGINT NULL,
  segment_id BIGINT NULL,
  context_id BIGINT NULL,
  snapshot_json JSON NOT NULL,
  created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  UNIQUE KEY favorite_line_source (user_id,source_key),
  INDEX favorite_line_chronology (user_id,created_at DESC,id DESC),
  INDEX favorite_line_video (user_id,source_video_id,segment_id),
  INDEX favorite_line_context (user_id,context_id),
  FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE
);

INSERT INTO favorite_line(user_id,source_key,source_video_id,segment_id,context_id,snapshot_json,created_at)
SELECT user_id,item_key,source_video_id,
       CASE WHEN item_key LIKE 'sentence:%' THEN CAST(SUBSTRING_INDEX(item_key,':',-1) AS UNSIGNED) END,
       CASE WHEN item_key LIKE 'context:%' THEN CAST(SUBSTRING_INDEX(item_key,':',-1) AS UNSIGNED) END,
       snapshot_json,created_at
FROM review_item
WHERE item_key REGEXP '^(sentence|context):[0-9]+$';
