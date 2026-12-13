CREATE TABLE learning_activity (
    user_id BIGINT NOT NULL,
    video_id BIGINT NOT NULL,
    start_ms BIGINT NOT NULL,
    end_ms BIGINT NOT NULL,
    PRIMARY KEY (user_id, start_ms, video_id, end_ms),
    FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE
);
