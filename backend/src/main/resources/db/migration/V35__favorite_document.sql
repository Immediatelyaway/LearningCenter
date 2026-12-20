CREATE TABLE IF NOT EXISTS favorite_document (
    user_id BIGINT PRIMARY KEY,
    document_id BIGINT NOT NULL UNIQUE,
    FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE,
    FOREIGN KEY (document_id) REFERENCES reading_document(id) ON DELETE CASCADE
);
