CREATE TABLE library_folder (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, parent_id BIGINT,
    name VARCHAR(200) NOT NULL, root_flag BOOLEAN NOT NULL DEFAULT FALSE,
    deleted_at TIMESTAMP(3) NULL, trash_batch_id CHAR(36),
    active_name VARCHAR(200) GENERATED ALWAYS AS (IF(deleted_at IS NULL, name, NULL)) STORED,
    root_owner BIGINT GENERATED ALWAYS AS (IF(root_flag, user_id, NULL)) VIRTUAL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY folder_active_name (user_id, parent_id, active_name), UNIQUE KEY folder_root_owner (root_owner),
    INDEX folder_tree (user_id, parent_id, deleted_at),
    FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE,
    FOREIGN KEY (parent_id) REFERENCES library_folder(id)
);
CREATE TABLE video (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, folder_id BIGINT NOT NULL,
    title VARCHAR(200) NOT NULL, original_filename VARCHAR(255) NOT NULL, mime_type VARCHAR(100),
    duration_ms BIGINT, width INT, height INT, size_bytes BIGINT NOT NULL,
    media_status VARCHAR(24) NOT NULL DEFAULT 'PROCESSING', note TEXT,
    deleted_at TIMESTAMP(3) NULL, trash_batch_id CHAR(36),
    active_title VARCHAR(200) GENERATED ALWAYS AS (IF(deleted_at IS NULL, title, NULL)) STORED,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY video_active_title (user_id, folder_id, active_title),
    INDEX video_folder (user_id, folder_id, deleted_at), INDEX video_updated (user_id, updated_at),
    FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE,
    FOREIGN KEY (folder_id) REFERENCES library_folder(id)
);
CREATE TABLE media_asset (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, video_id BIGINT NOT NULL,
    asset_type VARCHAR(24) NOT NULL, storage_key VARCHAR(240) NOT NULL, mime_type VARCHAR(100) NOT NULL,
    size_bytes BIGINT NOT NULL, checksum CHAR(64), status VARCHAR(24) NOT NULL DEFAULT 'READY',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY media_key (storage_key), UNIQUE KEY video_asset_type (video_id, asset_type),
    FOREIGN KEY (video_id) REFERENCES video(id) ON DELETE CASCADE
);
CREATE TABLE user_tag (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, name VARCHAR(100) NOT NULL, color CHAR(7) NOT NULL,
    UNIQUE KEY tag_unique (user_id, name), FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE
);
CREATE TABLE video_tag (
    user_id BIGINT NOT NULL, video_id BIGINT NOT NULL, tag_id BIGINT NOT NULL,
    PRIMARY KEY (video_id, tag_id), INDEX tag_video (tag_id, video_id),
    FOREIGN KEY (video_id) REFERENCES video(id) ON DELETE CASCADE,
    FOREIGN KEY (tag_id) REFERENCES user_tag(id) ON DELETE CASCADE
);
CREATE TABLE upload_session (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, folder_id BIGINT,
    filename VARCHAR(255) NOT NULL, expected_size BIGINT NOT NULL, chunk_size INT NOT NULL,
    fingerprint VARCHAR(200) NOT NULL, status VARCHAR(24) NOT NULL, expires_at TIMESTAMP(3) NOT NULL,
    video_id BIGINT, task_id BIGINT, created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX upload_active (user_id, status, fingerprint), INDEX upload_expires (status, expires_at),
    FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE,
    FOREIGN KEY (folder_id) REFERENCES library_folder(id) ON DELETE SET NULL,
    FOREIGN KEY (video_id) REFERENCES video(id) ON DELETE CASCADE
);
CREATE TABLE upload_part (
    upload_id BIGINT NOT NULL, part_number INT NOT NULL, size_bytes BIGINT NOT NULL,
    checksum CHAR(64) NOT NULL, storage_key VARCHAR(240) NOT NULL,
    PRIMARY KEY (upload_id, part_number), FOREIGN KEY (upload_id) REFERENCES upload_session(id) ON DELETE CASCADE
);
CREATE TABLE async_task (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, resource_id BIGINT NOT NULL,
    type VARCHAR(40) NOT NULL, status VARCHAR(24) NOT NULL, stage VARCHAR(32),
    progress INT, processed_duration_ms BIGINT, total_duration_ms BIGINT, segment_count INT,
    input_json JSON NOT NULL, result_json JSON, error_code VARCHAR(60), error_message VARCHAR(1000),
    attempt INT NOT NULL DEFAULT 0, lease_owner VARCHAR(36), lease_until TIMESTAMP(3) NULL, heartbeat_at TIMESTAMP(3) NULL,
    idempotency_key VARCHAR(150),
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY task_idempotent (user_id, type, idempotency_key),
    INDEX task_by_user (user_id, status, created_at), INDEX task_queue (status, type, lease_until, id),
    FOREIGN KEY (resource_id) REFERENCES video(id) ON DELETE CASCADE
);
CREATE TABLE task_attempt (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, task_id BIGINT NOT NULL, attempt_no INT NOT NULL,
    started_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), finished_at TIMESTAMP(3) NULL,
    status VARCHAR(24) NOT NULL, error_summary VARCHAR(1000), checkpoint_json JSON,
    UNIQUE KEY attempt_no (task_id, attempt_no),
    FOREIGN KEY (task_id) REFERENCES async_task(id) ON DELETE CASCADE
);
CREATE TABLE task_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, task_id BIGINT NOT NULL, sequence BIGINT NOT NULL,
    event_type VARCHAR(32) NOT NULL, payload_json JSON NOT NULL, created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY event_sequence (task_id, sequence), INDEX event_retention (created_at),
    FOREIGN KEY (task_id) REFERENCES async_task(id) ON DELETE CASCADE
);
CREATE TABLE storage_cleanup (
    storage_key VARCHAR(240) PRIMARY KEY, created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);
