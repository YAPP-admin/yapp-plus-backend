ALTER TABLE notification_jobs DROP CONSTRAINT ck_notification_jobs_source;
ALTER TABLE notification_jobs ADD CONSTRAINT ck_notification_jobs_source CHECK ((
    (source='GENERAL' AND staff_id IS NOT NULL AND session_id IS NULL AND reminder_kind IS NULL AND valid_until IS NULL AND session_starts_at IS NULL AND session_ends_at IS NULL AND settlement_id IS NULL AND settlement_recipient_id IS NULL AND settlement_kind IS NULL AND title IS NULL AND char_length(content)<=120)
    OR (source='SESSION_REMINDER' AND staff_id IS NULL AND session_id IS NOT NULL AND reminder_kind IN ('DAY_BEFORE_REGULAR','BEFORE_ATTENDANCE_END','AFTER_REGULAR_START') AND target_role='PLAYER' AND target_position IS NULL AND scheduled_at IS NOT NULL AND valid_until IS NOT NULL AND session_starts_at IS NOT NULL AND session_ends_at IS NOT NULL AND session_ends_at>session_starts_at AND valid_until>scheduled_at AND settlement_id IS NULL AND settlement_recipient_id IS NULL AND settlement_kind IS NULL AND title IS NULL)
    OR (source='SETTLEMENT' AND staff_id IS NULL AND session_id IS NULL AND reminder_kind IS NULL AND valid_until IS NULL AND session_starts_at IS NULL AND session_ends_at IS NULL AND settlement_id IS NOT NULL AND settlement_recipient_id IS NOT NULL AND settlement_kind IN ('CREATED','REMINDER') AND settlement_activation_generation IS NOT NULL AND settlement_reminder_generation IS NOT NULL AND settlement_financial_version IS NOT NULL AND title IS NOT NULL AND char_length(content)<=256 AND target_role='ALL_USERS' AND target_position IS NULL)
    OR (source='TEAM_PHOTO_APPROVAL' AND staff_id IS NULL AND session_id IS NOT NULL
        AND reminder_kind IS NULL AND valid_until IS NULL AND session_starts_at IS NULL AND session_ends_at IS NULL
        AND settlement_id IS NULL AND settlement_recipient_id IS NULL AND settlement_kind IS NULL
        AND title IS NULL AND target_role='PLAYER' AND target_position IS NULL AND scheduled_at IS NULL
        AND navigation_target='HOME')
) IS TRUE);
CREATE UNIQUE INDEX uk_notification_team_photo_approval_event ON notification_jobs(idempotency_key)
    WHERE source='TEAM_PHOTO_APPROVAL';

