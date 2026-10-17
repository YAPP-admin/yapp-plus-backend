ALTER TABLE attendance_reports
    DROP CONSTRAINT ck_attendance_reports_assignment_status,
    DROP CONSTRAINT ck_attendance_reports_assignment;
ALTER TABLE attendance_report_histories
    DROP CONSTRAINT ck_attendance_report_histories_assignment_status,
    DROP CONSTRAINT ck_attendance_report_histories_assignment;

UPDATE attendance_reports
SET assignment_status = CASE assignment_status
    WHEN 'PENDING_ASSIGNMENT' THEN 'PENDING'
    WHEN 'ASSIGNED' THEN 'LINKED_TO_SESSION'
END;

UPDATE attendance_report_histories
SET assignment_status = CASE assignment_status
    WHEN 'PENDING_ASSIGNMENT' THEN 'PENDING'
    WHEN 'ASSIGNED' THEN 'LINKED_TO_SESSION'
END;

ALTER TABLE attendance_reports RENAME COLUMN assignment_status TO resolution_status;
ALTER TABLE attendance_reports RENAME COLUMN assigned_by_user_id TO resolved_by_user_id;
ALTER TABLE attendance_reports RENAME COLUMN assigned_at TO resolved_at;

ALTER TABLE attendance_report_histories RENAME COLUMN assignment_status TO resolution_status;
ALTER TABLE attendance_report_histories RENAME COLUMN assigned_by_user_id TO resolved_by_user_id;
ALTER TABLE attendance_report_histories RENAME COLUMN assigned_at TO resolved_at;

ALTER TABLE attendance_reports
    RENAME CONSTRAINT fk_attendance_reports_assigned_by_user TO fk_attendance_reports_resolved_by_user;
ALTER TABLE attendance_report_histories
    RENAME CONSTRAINT fk_attendance_report_histories_assigned_by_user TO fk_attendance_report_histories_resolved_by_user;

ALTER TABLE attendance_reports
    ADD CONSTRAINT ck_attendance_reports_resolution_status
        CHECK (resolution_status IN ('PENDING', 'LINKED_TO_SESSION')),
    ADD CONSTRAINT ck_attendance_reports_resolution CHECK (
        (
            resolution_status = 'PENDING'
            AND target_session_id IS NULL
            AND resolved_by_user_id IS NULL
            AND resolved_at IS NULL
        )
        OR
        (
            resolution_status = 'LINKED_TO_SESSION'
            AND target_session_id IS NOT NULL
            AND resolved_by_user_id IS NOT NULL
            AND resolved_at IS NOT NULL
            AND resolved_at >= submitted_at
        )
    );

ALTER TABLE attendance_report_histories
    ADD CONSTRAINT ck_attendance_report_histories_resolution_status
        CHECK (resolution_status IN ('PENDING', 'LINKED_TO_SESSION')),
    ADD CONSTRAINT ck_attendance_report_histories_resolution CHECK (
        (
            resolution_status = 'PENDING'
            AND target_session_id IS NULL
            AND resolved_by_user_id IS NULL
            AND resolved_at IS NULL
        )
        OR
        (
            resolution_status = 'LINKED_TO_SESSION'
            AND target_session_id IS NOT NULL
            AND resolved_by_user_id IS NOT NULL
            AND resolved_at IS NOT NULL
        )
    );
