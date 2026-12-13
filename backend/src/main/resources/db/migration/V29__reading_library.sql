ALTER TABLE reading_document
    ADD COLUMN folder_id BIGINT NULL,
    ADD CONSTRAINT reading_document_folder FOREIGN KEY (folder_id) REFERENCES library_folder(id) ON DELETE SET NULL;
