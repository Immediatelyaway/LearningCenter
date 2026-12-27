-- A video deck is a live view of favorites. Only answers need to persist.
CREATE TABLE IF NOT EXISTS video_practice_answer (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    video_id BIGINT NOT NULL,
    item_key VARCHAR(32) NOT NULL,
    material VARCHAR(12) NOT NULL,
    outcome VARCHAR(12) NOT NULL,
    attempt VARCHAR(64) NOT NULL,
    answered_at TIMESTAMP(3) NOT NULL,
    due_at TIMESTAMP(3) NOT NULL,
    interval_minutes INT NOT NULL,
    streak INT NOT NULL,
    reviews INT NOT NULL,
    lapses INT NOT NULL,
    UNIQUE KEY video_answer_once (user_id,video_id,item_key,attempt),
    INDEX video_answer_latest (user_id,video_id,item_key,id),
    INDEX video_answer_days (user_id,answered_at),
    FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE,
    FOREIGN KEY (video_id) REFERENCES video(id) ON DELETE CASCADE
);
