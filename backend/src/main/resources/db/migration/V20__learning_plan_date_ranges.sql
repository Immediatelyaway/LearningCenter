ALTER TABLE learning_plan ADD COLUMN start_date DATE NULL AFTER notes;

UPDATE learning_plan SET start_date=due_date, updated_at=updated_at WHERE start_date IS NULL;

ALTER TABLE learning_plan
    MODIFY COLUMN start_date DATE NOT NULL,
    ADD CONSTRAINT learning_plan_date_order CHECK (start_date <= due_date),
    ADD INDEX learning_plan_interval (user_id, start_date, due_date);
