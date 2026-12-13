CREATE TABLE ai_model_usage (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 user_id BIGINT NOT NULL,
 task_id BIGINT NULL,
 provider_id BIGINT NULL,
 provider_name VARCHAR(120) NULL,
 model_identifier VARCHAR(200) NOT NULL,
 purpose VARCHAR(40) NOT NULL,
 input_tokens BIGINT NULL,
 output_tokens BIGINT NULL,
 total_tokens BIGINT NULL,
 occurred_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 KEY idx_ai_usage_user_time (user_id,occurred_at),
 FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE
);
