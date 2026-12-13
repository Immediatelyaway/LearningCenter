ALTER TABLE user_word
    ADD COLUMN unfavorited_at TIMESTAMP(3) NULL,
    ADD INDEX user_word_active_chronology (user_id, unfavorited_at, created_at, id);
