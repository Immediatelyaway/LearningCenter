CREATE TABLE learning_plan (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    parent_id BIGINT,
    title VARCHAR(160) NOT NULL,
    notes TEXT NOT NULL,
    due_date DATE NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PLANNED',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT learning_plan_status CHECK (status IN ('PLANNED', 'COMPLETED', 'CANCELLED')),
    UNIQUE KEY learning_plan_owner_id (user_id, id),
    KEY learning_plan_calendar (user_id, due_date, id),
    KEY learning_plan_children (user_id, parent_id, id),
    FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE,
    FOREIGN KEY (user_id, parent_id) REFERENCES learning_plan(user_id, id) ON DELETE CASCADE
);

CREATE TABLE learning_plan_video (
    plan_id BIGINT NOT NULL,
    -- Keep the selected video and its display details when the library purges the original.
    video_id BIGINT NOT NULL,
    display_order SMALLINT NOT NULL,
    saved_title VARCHAR(200) NOT NULL,
    saved_duration_ms BIGINT,
    PRIMARY KEY (plan_id, video_id),
    KEY learning_plan_video_order (plan_id, display_order),
    FOREIGN KEY (plan_id) REFERENCES learning_plan(id) ON DELETE CASCADE
);
