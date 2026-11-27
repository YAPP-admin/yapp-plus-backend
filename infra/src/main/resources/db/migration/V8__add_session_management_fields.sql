ALTER TABLE sessions
    ALTER COLUMN location_url DROP NOT NULL;

ALTER TABLE sessions
    DROP CONSTRAINT ck_sessions_location_url_not_blank;

ALTER TABLE sessions
    ADD COLUMN deleted_at TIMESTAMPTZ;

CREATE INDEX ix_sessions_active_cohort_starts_at
    ON sessions (cohort_id, starts_at)
    WHERE deleted_at IS NULL;
