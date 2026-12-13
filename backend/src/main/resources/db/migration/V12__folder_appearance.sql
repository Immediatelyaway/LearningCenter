ALTER TABLE library_folder
    ADD COLUMN icon VARCHAR(48) NOT NULL DEFAULT 'folder',
    ADD COLUMN color CHAR(7) NULL;
