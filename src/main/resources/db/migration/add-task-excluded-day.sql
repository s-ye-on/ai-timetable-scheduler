CREATE TABLE IF NOT EXISTS task_excluded_day (
    task_id BIGINT NOT NULL,
    day_of_week VARCHAR(10) NOT NULL,
    PRIMARY KEY (task_id, day_of_week),
    CONSTRAINT fk_task_excluded_day_task FOREIGN KEY (task_id) REFERENCES task (id),
    CONSTRAINT ck_task_excluded_day CHECK (day_of_week IN ('MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY'))
);
