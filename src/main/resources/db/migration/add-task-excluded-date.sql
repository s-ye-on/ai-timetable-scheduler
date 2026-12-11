CREATE TABLE IF NOT EXISTS task_excluded_date (
    task_id BIGINT NOT NULL,
    excluded_date DATE NOT NULL,
    PRIMARY KEY (task_id, excluded_date),
    CONSTRAINT fk_task_excluded_date_task FOREIGN KEY (task_id) REFERENCES task (id)
);
