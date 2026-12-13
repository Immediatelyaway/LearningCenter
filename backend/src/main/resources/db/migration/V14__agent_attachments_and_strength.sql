ALTER TABLE agent_chat ADD COLUMN strength VARCHAR(12) NOT NULL DEFAULT 'BALANCED';

CREATE TABLE agent_chat_attachment (
    message_id BIGINT NOT NULL,
    file_index TINYINT UNSIGNED NOT NULL,
    contents MEDIUMBLOB NOT NULL,
    PRIMARY KEY (message_id,file_index),
    FOREIGN KEY (message_id) REFERENCES agent_chat_message(id) ON DELETE CASCADE
);
