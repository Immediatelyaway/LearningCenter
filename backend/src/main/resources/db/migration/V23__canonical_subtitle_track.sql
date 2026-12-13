CREATE TABLE subtitle_recognition_draft (
  task_id BIGINT NOT NULL PRIMARY KEY,
  track_id BIGINT NOT NULL UNIQUE,
  title VARCHAR(240) NOT NULL,
  native_language VARCHAR(64) NOT NULL,
  learning_language VARCHAR(64) NOT NULL,
  base_revision BIGINT NOT NULL,
  FOREIGN KEY (task_id) REFERENCES async_task(id) ON DELETE CASCADE,
  FOREIGN KEY (track_id) REFERENCES subtitle_track(id) ON DELETE CASCADE
);

CREATE TABLE subtitle_recognition_segment (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  task_id BIGINT NOT NULL,
  external_segment_key VARCHAR(160) COLLATE utf8mb4_bin NOT NULL,
  start_ms BIGINT NOT NULL,
  end_ms BIGINT NOT NULL,
  learning_text TEXT NOT NULL,
  native_text TEXT NOT NULL,
  status VARCHAR(16) NOT NULL,
  revision BIGINT NOT NULL,
  sources_json JSON NOT NULL,
  metadata_json JSON NOT NULL,
  FOREIGN KEY (task_id) REFERENCES subtitle_recognition_draft(task_id) ON DELETE CASCADE,
  UNIQUE KEY uq_recognition_segment_key (task_id, external_segment_key),
  INDEX subtitle_recognition_segment_time (task_id, start_ms, id),
  CHECK (start_ms >= 0 AND end_ms > start_ms)
);

CREATE TEMPORARY TABLE subtitle_canonical (
  video_id BIGINT NOT NULL PRIMARY KEY,
  track_id BIGINT NOT NULL
);

INSERT INTO subtitle_canonical(video_id, track_id)
SELECT video_id, id
FROM (
  SELECT t.video_id, t.id,
    ROW_NUMBER() OVER (PARTITION BY t.video_id ORDER BY
      (t.status='ARCHIVED'),
      CASE
        WHEN EXISTS (SELECT 1 FROM subtitle_segment s WHERE s.track_id=t.id AND s.status='final')
          THEN CASE WHEN t.status='READY' THEN 0 ELSE 1 END
        WHEN t.status='READY' THEN 2
        ELSE 3
      END,
      COALESCE(v.corpus_track_id=t.id, FALSE) DESC,
      COALESCE(p.active_track_id=t.id, FALSE) DESC,
      t.updated_at DESC, t.id DESC) AS rank_no
  FROM subtitle_track t
  JOIN video v ON v.id=t.video_id
  LEFT JOIN study_progress p ON p.video_id=t.video_id AND p.user_id=t.user_id
) ranked
WHERE rank_no=1;

-- A checkpoint still points to generated cues from its original automatic draft.
CREATE TEMPORARY TABLE subtitle_pending_source (
  track_id BIGINT NOT NULL PRIMARY KEY,
  source_id BIGINT NOT NULL,
  task_id BIGINT NOT NULL
);

INSERT INTO subtitle_pending_source(track_id, source_id, task_id)
SELECT c.track_id, t.id, a.id
FROM subtitle_canonical c
JOIN subtitle_track t ON t.video_id=c.video_id
JOIN async_task a ON a.id=t.task_id AND a.user_id=t.user_id AND a.resource_id=t.video_id
WHERE t.active_auto_slot=1 AND t.status IN ('DRAFT','PARTIAL')
  AND a.type='AI_RECOGNITION' AND a.status IN ('QUEUED','RUNNING','CANCEL_REQUESTED','FAILED','CANCELLED');

INSERT INTO subtitle_recognition_draft(task_id, track_id, title, native_language, learning_language, base_revision)
SELECT p.task_id, p.track_id, source.title, source.native_language, source.learning_language, target.revision
FROM subtitle_pending_source p
JOIN subtitle_track source ON source.id=p.source_id
JOIN subtitle_track target ON target.id=p.track_id;

INSERT INTO subtitle_recognition_segment(task_id, external_segment_key, start_ms, end_ms, learning_text, native_text,
                                         status, revision, sources_json, metadata_json)
SELECT p.task_id, s.external_segment_key, s.start_ms, s.end_ms, s.learning_text, s.native_text,
       s.status, s.revision, s.sources_json, s.metadata_json
FROM subtitle_pending_source p JOIN subtitle_segment s ON s.track_id=p.source_id
WHERE NOT JSON_CONTAINS(s.sources_json,JSON_QUOTE('MANUAL'));

UPDATE async_task a JOIN subtitle_pending_source p ON p.task_id=a.id
SET a.input_json=JSON_SET(a.input_json,'$.trackId',CAST(p.track_id AS CHAR));

UPDATE subtitle_track t JOIN subtitle_pending_source p ON p.track_id=t.id
SET t.task_id=p.task_id;

UPDATE study_progress p JOIN subtitle_canonical c ON c.video_id=p.video_id
SET p.active_track_id=c.track_id
WHERE p.active_track_id IS NOT NULL AND p.active_track_id<>c.track_id;

UPDATE user_word_context w JOIN subtitle_canonical c ON c.video_id=w.video_id
SET w.track_id=c.track_id
WHERE w.track_id IS NOT NULL AND w.track_id<>c.track_id;

UPDATE favorite_line f JOIN subtitle_canonical c ON c.video_id=f.source_video_id
SET f.snapshot_json=JSON_SET(f.snapshot_json,'$.trackId',CAST(c.track_id AS CHAR))
WHERE JSON_TYPE(JSON_EXTRACT(f.snapshot_json,'$.trackId'))='STRING'
  AND JSON_UNQUOTE(JSON_EXTRACT(f.snapshot_json,'$.trackId'))<>CAST(c.track_id AS CHAR);

UPDATE review_item r JOIN subtitle_canonical c ON c.video_id=r.source_video_id
SET r.snapshot_json=JSON_SET(r.snapshot_json,'$.trackId',CAST(c.track_id AS CHAR))
WHERE JSON_TYPE(JSON_EXTRACT(r.snapshot_json,'$.trackId'))='STRING'
  AND JSON_UNQUOTE(JSON_EXTRACT(r.snapshot_json,'$.trackId'))<>CAST(c.track_id AS CHAR);

UPDATE video v
LEFT JOIN subtitle_canonical c ON c.video_id=v.id
LEFT JOIN subtitle_track t ON t.id=c.track_id
SET v.corpus_track_id=CASE WHEN t.status='READY' THEN t.id ELSE NULL END
WHERE v.corpus_track_id IS NOT NULL OR t.status='READY';

DELETE t FROM subtitle_track t JOIN subtitle_canonical c ON c.video_id=t.video_id
WHERE t.id<>c.track_id;

UPDATE subtitle_track
SET parent_track_id=NULL, status=IF(status='ARCHIVED','PARTIAL',status)
WHERE parent_track_id IS NOT NULL OR status='ARCHIVED';

DROP TEMPORARY TABLE subtitle_pending_source;
DROP TEMPORARY TABLE subtitle_canonical;

ALTER TABLE subtitle_track
  DROP INDEX uq_current_auto_track,
  DROP COLUMN active_auto_slot,
  ADD UNIQUE KEY uq_subtitle_track_video (video_id);
