CREATE TABLE agent_chat_group (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    name VARCHAR(100) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY agent_group_owner_name (user_id, name),
    FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE
);

CREATE TABLE agent_chat (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    group_id BIGINT NULL,
    title VARCHAR(120) NOT NULL,
    favorited BOOLEAN NOT NULL DEFAULT FALSE,
    model_id BIGINT NULL,
    approval VARCHAR(20) NOT NULL DEFAULT 'CHANGES',
    run_token CHAR(36) NULL,
    run_until TIMESTAMP(3) NULL,
    run_state JSON NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    KEY agent_chat_owner_activity (user_id, updated_at, id),
    FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE,
    FOREIGN KEY (group_id) REFERENCES agent_chat_group(id) ON DELETE SET NULL,
    FOREIGN KEY (model_id) REFERENCES ai_model(id) ON DELETE SET NULL
);

CREATE TABLE agent_chat_message (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    chat_id BIGINT NOT NULL,
    role VARCHAR(16) NOT NULL,
    text MEDIUMTEXT NOT NULL,
    details JSON NULL,
    attachments JSON NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY agent_message_history (chat_id, id),
    FOREIGN KEY (chat_id) REFERENCES agent_chat(id) ON DELETE CASCADE
);

CREATE TABLE agent_chat_pending (
    id CHAR(36) PRIMARY KEY,
    chat_id BIGINT NOT NULL,
    kind VARCHAR(16) NOT NULL,
    tool VARCHAR(40) NOT NULL,
    title VARCHAR(120) NOT NULL,
    description VARCHAR(4000) NOT NULL,
    options JSON NOT NULL,
    payload JSON NOT NULL,
    attachment_message_id BIGINT NULL,
    UNIQUE KEY agent_chat_single_pending (chat_id),
    FOREIGN KEY (chat_id) REFERENCES agent_chat(id) ON DELETE CASCADE
);
ALTER TABLE async_task
    MODIFY resource_id BIGINT NULL,
    ADD COLUMN agent_chat_id BIGINT,
    ADD CONSTRAINT async_task_agent_chat FOREIGN KEY (agent_chat_id) REFERENCES agent_chat(id) ON DELETE CASCADE;
