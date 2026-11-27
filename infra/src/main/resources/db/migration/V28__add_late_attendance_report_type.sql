ALTER TABLE attendance_report_submissions
    DROP CONSTRAINT ck_attendance_report_submissions_type;

ALTER TABLE attendance_report_submissions
    ADD CONSTRAINT ck_attendance_report_submissions_type
        CHECK (report_type IN ('ONE_HOUR_LATE', 'THREE_HOUR_LATE', 'LATE', 'EARLY_LEAVE', 'ABSENT'));
