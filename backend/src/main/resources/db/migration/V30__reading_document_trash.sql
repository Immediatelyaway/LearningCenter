ALTER TABLE reading_document
    ADD COLUMN deleted_at TIMESTAMP(3) NULL,
    ADD COLUMN trash_batch_id CHAR(36) NULL,
    ADD INDEX reading_document_folder_lookup (user_id, folder_id, deleted_at, updated_at),
    ADD INDEX reading_document_trash_lookup (user_id, deleted_at);
