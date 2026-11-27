ALTER TABLE notification_jobs
    ALTER COLUMN staff_id DROP NOT NULL,
    ADD COLUMN source VARCHAR(30) NOT NULL DEFAULT 'GENERAL',
    ADD COLUMN session_id BIGINT REFERENCES sessions(id),
    ADD COLUMN reminder_kind VARCHAR(40),
    ADD COLUMN valid_until TIMESTAMPTZ,
    ADD COLUMN session_starts_at TIMESTAMPTZ,
    ADD COLUMN session_ends_at TIMESTAMPTZ,
    ADD CONSTRAINT ck_notification_jobs_source CHECK ((
        (source = 'GENERAL' AND staff_id IS NOT NULL AND session_id IS NULL AND reminder_kind IS NULL
          AND valid_until IS NULL AND session_starts_at IS NULL AND session_ends_at IS NULL)
        OR (source = 'SESSION_REMINDER' AND staff_id IS NULL AND session_id IS NOT NULL
          AND reminder_kind IN ('DAY_BEFORE_REGULAR','BEFORE_ATTENDANCE_END','AFTER_REGULAR_START')
          AND target_role = 'PLAYER' AND target_position IS NULL AND scheduled_at IS NOT NULL
          AND valid_until IS NOT NULL AND session_starts_at IS NOT NULL AND session_ends_at IS NOT NULL
          AND session_ends_at > session_starts_at AND valid_until > scheduled_at)
    ) IS TRUE);
CREATE UNIQUE INDEX uk_notification_jobs_session_reminder
    ON notification_jobs(session_id, reminder_kind) WHERE source = 'SESSION_REMINDER';
ALTER TABLE notification_deliveries DROP CONSTRAINT notification_deliveries_status_check;
ALTER TABLE notification_deliveries ADD CONSTRAINT notification_deliveries_status_check
    CHECK (status IN ('PENDING','CLAIMED','ACCEPTED','RETRY_PENDING','FAILED','SKIPPED'));

-- First enabled worker activation, not migration/deployment time: do not replay the disabled period.
CREATE TABLE session_reminder_dispatch_state (
    singleton BOOLEAN PRIMARY KEY DEFAULT TRUE CHECK (singleton),
    activated_at TIMESTAMPTZ NOT NULL
);
