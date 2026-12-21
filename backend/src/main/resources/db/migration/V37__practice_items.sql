-- Searchable question history. Hiding a row never changes a saved paper or its score.
CREATE TABLE IF NOT EXISTS practice_item (
    round_id BIGINT NOT NULL,
    question_no INT NOT NULL,
    question_key VARCHAR(300) NOT NULL,
    material VARCHAR(12) NOT NULL,
    mode_code VARCHAR(24) NOT NULL,
    english MEDIUMTEXT NOT NULL,
    translation MEDIUMTEXT NOT NULL,
    outcome VARCHAR(16) NOT NULL,
    response MEDIUMTEXT,
    activity_at TIMESTAMP(3) NOT NULL,
    hidden BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (round_id, question_no),
    FOREIGN KEY (round_id) REFERENCES practice_round(id) ON DELETE CASCADE
);
