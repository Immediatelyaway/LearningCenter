ALTER TABLE video ADD COLUMN local_file_key CHAR(36) NULL,
    ADD UNIQUE KEY video_local_file_key (user_id, local_file_key);
