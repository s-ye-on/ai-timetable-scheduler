-- H2 2.4.240 may evaluate a constant IN list using the connection that created the check.
-- Install each equivalent check before dropping the old one so retries are safe.
ALTER TABLE preference ADD CONSTRAINT IF NOT EXISTS ck_preference_time_range_values
    CHECK (ARRAY_CONTAINS(ARRAY['MORNING', 'LUNCH', 'AFTERNOON', 'EVENING', 'ANYTIME'], preferred_time_range));
ALTER TABLE preference DROP CONSTRAINT IF EXISTS ck_preference_time_range;

ALTER TABLE preference ADD CONSTRAINT IF NOT EXISTS ck_preference_density_values
    CHECK (ARRAY_CONTAINS(ARRAY['COMPACT', 'BALANCED', 'RELAXED'], schedule_density));
ALTER TABLE preference DROP CONSTRAINT IF EXISTS ck_preference_density;

ALTER TABLE preference ADD CONSTRAINT IF NOT EXISTS ck_preference_deadline_timing_values
    CHECK (ARRAY_CONTAINS(ARRAY['ASAP', 'BALANCED', 'NEAR_DEADLINE'], deadline_timing));
ALTER TABLE preference DROP CONSTRAINT IF EXISTS ck_preference_deadline_timing;

ALTER TABLE timetable_slot ADD CONSTRAINT IF NOT EXISTS ck_timetable_slot_day_of_week_values
    CHECK (ARRAY_CONTAINS(ARRAY['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY'], day_of_week));
ALTER TABLE timetable_slot DROP CONSTRAINT IF EXISTS ck_timetable_slot_day_of_week;

ALTER TABLE task ADD CONSTRAINT IF NOT EXISTS ck_task_category_values
    CHECK (ARRAY_CONTAINS(ARRAY['STUDY', 'ASSIGNMENT', 'APPOINTMENT', 'PERSONAL'], category));
ALTER TABLE task DROP CONSTRAINT IF EXISTS ck_task_category;

ALTER TABLE task ADD CONSTRAINT IF NOT EXISTS ck_task_preferred_day_of_week_values
    CHECK (preferred_day_of_week IS NULL OR ARRAY_CONTAINS(ARRAY['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY'], preferred_day_of_week));
ALTER TABLE task DROP CONSTRAINT IF EXISTS ck_task_preferred_day_of_week;

ALTER TABLE task ADD CONSTRAINT IF NOT EXISTS ck_task_preferred_time_range_values
    CHECK (preferred_time_range IS NULL OR ARRAY_CONTAINS(ARRAY['MORNING', 'LUNCH', 'AFTERNOON', 'EVENING', 'ANYTIME'], preferred_time_range));
ALTER TABLE task DROP CONSTRAINT IF EXISTS ck_task_preferred_time_range;

ALTER TABLE task ADD CONSTRAINT IF NOT EXISTS ck_task_priority_values
    CHECK (ARRAY_CONTAINS(ARRAY['HIGH', 'NORMAL', 'LOW'], priority));
ALTER TABLE task DROP CONSTRAINT IF EXISTS ck_task_priority;

ALTER TABLE task ADD CONSTRAINT IF NOT EXISTS ck_task_status_values
    CHECK (ARRAY_CONTAINS(ARRAY['UNSCHEDULED', 'SCHEDULED', 'COMPLETED', 'CANCELED'], status));
ALTER TABLE task DROP CONSTRAINT IF EXISTS ck_task_status;
