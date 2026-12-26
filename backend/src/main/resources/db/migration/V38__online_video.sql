-- The platform reference survives attaching a local source. Never store signed media URLs.
CREATE TABLE IF NOT EXISTS online_video (
    video_id BIGINT NOT NULL PRIMARY KEY,
    source_url VARCHAR(255) NOT NULL,
    start_seconds INT NOT NULL DEFAULT 0,
    FOREIGN KEY (video_id) REFERENCES video(id) ON DELETE CASCADE
);
