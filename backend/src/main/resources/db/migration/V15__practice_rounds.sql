CREATE TABLE practice_round (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    title VARCHAR(100) NOT NULL,
    judge_mode VARCHAR(20) NOT NULL,
    requested INT NOT NULL,
    question_count INT NOT NULL,
    settings JSON NOT NULL,
    questions JSON NOT NULL,
    state JSON NOT NULL,
    revision INT NOT NULL DEFAULT 1,
    submitted BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    KEY practice_round_owner_updated (user_id, updated_at, id),
    FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE
);
