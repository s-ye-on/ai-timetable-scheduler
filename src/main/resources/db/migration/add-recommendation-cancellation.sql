ALTER TABLE recommendation ADD COLUMN IF NOT EXISTS google_calendar_id VARCHAR(255);

-- Older Hibernate-created databases used a native ENUM without the cancellation states.
ALTER TABLE recommendation ALTER COLUMN status SET DATA TYPE VARCHAR(20);

ALTER TABLE recommendation ADD CONSTRAINT IF NOT EXISTS ck_recommendation_status_values
    CHECK (ARRAY_CONTAINS(ARRAY['PROPOSED', 'SELECTED', 'REJECTED', 'EXPIRED', 'SYNCED', 'SYNC_FAILED', 'CANCEL_PENDING', 'CANCELED'], status));
ALTER TABLE recommendation DROP CONSTRAINT IF EXISTS ck_recommendation_cancellation_status;
ALTER TABLE recommendation DROP CONSTRAINT IF EXISTS ck_recommendation_status;
