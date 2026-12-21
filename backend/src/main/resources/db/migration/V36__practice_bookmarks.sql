-- Zero marks the whole round. Questions have stable one-based positions within a saved round.
CREATE TABLE IF NOT EXISTS practice_bookmark (
    round_id BIGINT NOT NULL,
    question_no INT NOT NULL,
    PRIMARY KEY (round_id, question_no),
    FOREIGN KEY (round_id) REFERENCES practice_round(id) ON DELETE CASCADE
);
