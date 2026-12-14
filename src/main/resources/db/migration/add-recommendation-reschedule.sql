ALTER TABLE recommendation ADD COLUMN IF NOT EXISTS rescheduled_start_at TIMESTAMP(6);
ALTER TABLE recommendation ADD COLUMN IF NOT EXISTS rescheduled_end_at TIMESTAMP(6);
ALTER TABLE recommendation ADD COLUMN IF NOT EXISTS pending_reschedule_start_at TIMESTAMP(6);
ALTER TABLE recommendation ADD COLUMN IF NOT EXISTS pending_reschedule_etag VARCHAR(255);
ALTER TABLE recommendation ADD COLUMN IF NOT EXISTS schedule_revision VARCHAR(36);
