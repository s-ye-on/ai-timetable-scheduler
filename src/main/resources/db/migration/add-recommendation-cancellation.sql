ALTER TABLE recommendation ADD COLUMN IF NOT EXISTS google_calendar_id VARCHAR(255);

-- Add the expanded constraint before removing the narrower legacy constraint.
ALTER TABLE recommendation ADD CONSTRAINT IF NOT EXISTS ck_recommendation_cancellation_status
    CHECK (status IN ('PROPOSED', 'SELECTED', 'REJECTED', 'EXPIRED', 'SYNCED', 'SYNC_FAILED', 'CANCEL_PENDING', 'CANCELED'));
ALTER TABLE recommendation DROP CONSTRAINT IF EXISTS ck_recommendation_status;
