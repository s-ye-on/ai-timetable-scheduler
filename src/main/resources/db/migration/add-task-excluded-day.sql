CREATE TABLE IF NOT EXISTS task_excluded_day (
    task_id BIGINT NOT NULL,
    day_of_week VARCHAR(10) NOT NULL,
    PRIMARY KEY (task_id, day_of_week),
    CONSTRAINT fk_task_excluded_day_task FOREIGN KEY (task_id) REFERENCES task (id)
);

ALTER TABLE task_excluded_day ADD CONSTRAINT IF NOT EXISTS ck_task_excluded_day_values
    CHECK (ARRAY_CONTAINS(ARRAY['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY'], day_of_week));
ALTER TABLE task_excluded_day DROP CONSTRAINT IF EXISTS ck_task_excluded_day;
