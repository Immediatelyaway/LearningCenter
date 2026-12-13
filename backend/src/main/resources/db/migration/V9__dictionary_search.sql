ALTER TABLE vocabulary_category
    ADD COLUMN group_name VARCHAR(80) NULL;

ALTER TABLE dictionary_entry
    ADD COLUMN frequency_rank INT UNSIGNED NULL,
    ADD COLUMN phonetic_unspecified VARCHAR(180) NULL;

ALTER TABLE dictionary_sense
    ADD FULLTEXT INDEX dictionary_sense_native_ft (definition_native) WITH PARSER ngram;
