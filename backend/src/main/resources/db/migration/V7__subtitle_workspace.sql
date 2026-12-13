ALTER TABLE study_note
  ADD COLUMN segment_id BIGINT NULL,
  ADD CONSTRAINT fk_study_note_segment FOREIGN KEY (segment_id) REFERENCES subtitle_segment(id) ON DELETE SET NULL,
  ADD UNIQUE KEY uq_study_note_segment (user_id, segment_id);

CREATE TEMPORARY TABLE subtitle_auto_canonical (
  video_id BIGINT PRIMARY KEY,
  track_id BIGINT NOT NULL
);

INSERT INTO subtitle_auto_canonical (video_id, track_id)
SELECT video_id, COALESCE(MAX(CASE WHEN status='READY' THEN id END), MAX(id))
FROM subtitle_track WHERE source='AI' GROUP BY video_id;

UPDATE subtitle_segment s
JOIN subtitle_track t ON t.id=s.track_id
JOIN subtitle_auto_canonical c ON c.video_id=t.video_id
SET s.track_id=c.track_id, s.external_segment_key=CONCAT('legacy-manual-', s.id)
WHERE t.source='AI' AND t.id<>c.track_id AND JSON_CONTAINS(s.sources_json, JSON_QUOTE('MANUAL'));

UPDATE study_progress p
JOIN subtitle_track t ON t.id=p.active_track_id
JOIN subtitle_auto_canonical c ON c.video_id=p.video_id
SET p.active_track_id=c.track_id
WHERE t.source='AI' AND t.id<>c.track_id;

UPDATE video v
JOIN subtitle_track t ON t.id=v.corpus_track_id
JOIN subtitle_auto_canonical c ON c.video_id=v.id
SET v.corpus_track_id=c.track_id
WHERE t.source='AI' AND t.id<>c.track_id;

UPDATE subtitle_track t
JOIN subtitle_auto_canonical c ON c.video_id=t.video_id
SET t.status='ARCHIVED'
WHERE t.source='AI' AND t.id<>c.track_id;

DROP TEMPORARY TABLE subtitle_auto_canonical;

ALTER TABLE subtitle_track
  ADD COLUMN active_auto_slot TINYINT GENERATED ALWAYS AS
    (CASE WHEN source='AI' AND status<>'ARCHIVED' THEN 1 ELSE NULL END) STORED,
  ADD UNIQUE KEY uq_current_auto_track (video_id, active_auto_slot);
