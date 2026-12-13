CREATE TABLE ai_provider (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 user_id BIGINT NOT NULL,
 name VARCHAR(120) NOT NULL,
 provider_type VARCHAR(40) NOT NULL,
 api_protocol VARCHAR(40) NOT NULL,
 base_url VARCHAR(600) NOT NULL,
 encrypted_key VARBINARY(4096) NULL,
 key_version INT NOT NULL DEFAULT 0,
 enabled BOOLEAN NOT NULL DEFAULT TRUE,
 timeout_ms INT NOT NULL,
 max_retries INT NOT NULL DEFAULT 0,
 extra_config_json JSON NOT NULL,
 revision BIGINT NOT NULL DEFAULT 1,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 UNIQUE KEY uq_provider_name (user_id,name),
 FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE
);

CREATE TABLE ai_model (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 provider_id BIGINT NOT NULL,
 model_identifier VARCHAR(200) NOT NULL,
 display_name VARCHAR(200) NOT NULL,
 capabilities_json JSON NOT NULL,
 enabled BOOLEAN NOT NULL DEFAULT TRUE,
 UNIQUE KEY uq_provider_model (provider_id,model_identifier),
 FOREIGN KEY (provider_id) REFERENCES ai_provider(id) ON DELETE CASCADE
);

CREATE TABLE ai_model_binding (
 user_id BIGINT NOT NULL,
 purpose VARCHAR(30) NOT NULL,
 model_id BIGINT NOT NULL,
 PRIMARY KEY (user_id,purpose),
 FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE,
 FOREIGN KEY (model_id) REFERENCES ai_model(id) ON DELETE CASCADE
);

CREATE TABLE ai_config_snapshot (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 user_id BIGINT NOT NULL,
 task_id BIGINT NOT NULL,
 config_version INT NOT NULL,
 model_config_json JSON NOT NULL,
 credential_ref JSON NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uq_snapshot_task (task_id),
 FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE,
 FOREIGN KEY (task_id) REFERENCES async_task(id) ON DELETE CASCADE
);
