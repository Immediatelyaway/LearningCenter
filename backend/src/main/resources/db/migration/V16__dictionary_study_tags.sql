ALTER TABLE dictionary_entry_category
    ADD COLUMN study_visible BOOLEAN NOT NULL DEFAULT TRUE,
    ADD INDEX dictionary_visible_category (category_id,study_visible,entry_id);

CREATE VIEW dictionary_study_category AS
SELECT entry_id,category_id,source_id
FROM dictionary_entry_category
WHERE study_visible=TRUE;
