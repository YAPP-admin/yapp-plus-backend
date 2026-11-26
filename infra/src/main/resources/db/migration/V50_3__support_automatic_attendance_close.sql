ALTER TABLE team_attendance_photos
    ADD COLUMN automatically_approved BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT ck_team_photo_automatically_approved CHECK (
        NOT automatically_approved OR (status = 'APPROVED' AND decision_at IS NOT NULL AND decision_by_staff_id IS NULL)
    );

ALTER TABLE attendance_records ADD COLUMN normal_present_from_team_photo BOOLEAN NOT NULL DEFAULT FALSE;

-- Migrate only verified open TEAM attendance. Closed scores retain their original replay inputs.
UPDATE attendance_records ar SET normal_present_from_team_photo = TRUE, presence_status = 'PRESENT'
FROM sessions s
WHERE s.id = ar.session_id AND s.session_type = 'TEAM' AND s.attendance_closed_at IS NULL
  AND ar.presence_status NOT IN ('UNDECIDED', 'EXCUSED_ABSENCE') AND ar.staff_override_status IS NULL AND ar.verification_method = 'TEAM'
  AND EXISTS (
      SELECT 1 FROM team_attendance_photos p
      JOIN team_attendance_photo_members pm ON pm.photo_id = p.id
      WHERE p.session_id = ar.session_id AND p.status = 'APPROVED'
        AND p.submitted_at = ar.checked_in_at AND pm.membership_id = ar.membership_id AND pm.selected
  );

ALTER TABLE attendance_event_log
    DROP CONSTRAINT ck_attendance_events_source,
    ADD COLUMN automatic_photo_decision BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT ck_attendance_events_automatic_photo CHECK (
        NOT automatic_photo_decision OR (
            event_type = 'TEAM_PHOTO_DECISION' AND photo_decision IS NOT NULL
            AND photo_decision = 'APPROVED' AND actor_staff_id IS NULL
        )
    ),
    ADD CONSTRAINT ck_attendance_events_source CHECK (
        (event_type = 'REPORT_SUBMITTED' AND report_submission_id IS NOT NULL
          AND attendance_record_id IS NULL AND attendance_history_id IS NULL AND photo_id IS NULL
          AND actor_staff_id IS NULL AND badge_distributed IS NULL AND photo_decision IS NULL
          AND photo_selected IS NULL AND applied IS NULL AND previous_status IS NULL
          AND next_status IS NULL AND checked_in_at IS NULL AND early_leave_at IS NULL)
        OR (event_type IN ('APP_CHECK_IN','CODE_CHECK_IN') AND attendance_record_id IS NOT NULL
          AND checked_in_at IS NOT NULL AND (next_status IS NOT NULL OR legacy)
          AND report_submission_id IS NULL AND attendance_history_id IS NULL AND photo_id IS NULL
          AND actor_staff_id IS NULL AND badge_distributed IS NULL AND photo_decision IS NULL
          AND photo_selected IS NULL AND applied IS NULL AND previous_status IS NULL AND early_leave_at IS NULL)
        OR (event_type IN ('BADGE_DISTRIBUTED','BADGE_CANCELLED') AND attendance_record_id IS NOT NULL
          AND badge_distributed IS NOT NULL AND badge_distributed = (event_type = 'BADGE_DISTRIBUTED')
          AND actor_staff_id IS NOT NULL
          AND report_submission_id IS NULL AND attendance_history_id IS NULL AND photo_id IS NULL
          AND photo_decision IS NULL AND photo_selected IS NULL AND applied IS NULL
          AND previous_status IS NULL AND next_status IS NULL AND checked_in_at IS NULL AND early_leave_at IS NULL)
        OR (event_type = 'STAFF_CORRECTION' AND attendance_record_id IS NOT NULL
          AND attendance_history_id IS NOT NULL AND actor_staff_id IS NOT NULL
          AND (next_status IS NOT NULL OR legacy)
          AND report_submission_id IS NULL AND photo_id IS NULL AND badge_distributed IS NULL
          AND photo_decision IS NULL AND photo_selected IS NULL AND applied IS NULL)
        OR (event_type = 'TEAM_PHOTO_DECISION' AND photo_id IS NOT NULL AND (actor_staff_id IS NOT NULL OR automatic_photo_decision)
          AND photo_decision IS NOT NULL AND photo_decision IN ('APPROVED','REJECTED') AND photo_selected IS NOT NULL
          AND report_submission_id IS NULL AND attendance_record_id IS NULL
          AND attendance_history_id IS NULL AND badge_distributed IS NULL
          AND previous_status IS NULL AND checked_in_at IS NULL AND early_leave_at IS NULL)
    );

CREATE INDEX ix_sessions_due_attendance_close ON sessions (ends_at, id)
    WHERE attendance_closed_at IS NULL AND deleted_at IS NULL;

-- The first deployment does not backfill old ended sessions.
CREATE TABLE attendance_auto_close_activation (
    singleton BOOLEAN PRIMARY KEY DEFAULT TRUE CHECK (singleton),
    activated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);
INSERT INTO attendance_auto_close_activation DEFAULT VALUES;
