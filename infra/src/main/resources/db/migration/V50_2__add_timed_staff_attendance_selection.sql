-- Keep the previous status and score policy readable for already confirmed attendance.
ALTER TABLE attendance_records
    DROP CONSTRAINT ck_attendance_records_staff_policy_version,
    ADD COLUMN staff_timed_selection VARCHAR(20),
    ADD CONSTRAINT ck_attendance_records_staff_policy_version CHECK (
        (staff_override_policy_version IN (1, 2) AND staff_timed_selection IS NULL)
        OR (staff_override_policy_version = 3 AND staff_timed_selection IS NOT NULL AND staff_override_at IS NOT NULL)
    ),
    ADD CONSTRAINT ck_attendance_records_timed_selection CHECK (
        staff_timed_selection IN ('UNDECIDED', 'PRESENT', 'LATE', 'EARLY_LEAVE', 'LATE,EARLY_LEAVE', 'ABSENT', 'EXCUSED_ABSENCE')
    );

ALTER TABLE attendance_record_histories
    DROP CONSTRAINT ck_attendance_histories_staff_policy_version,
    ADD COLUMN previous_staff_timed_selection VARCHAR(20),
    ADD COLUMN next_staff_timed_selection VARCHAR(20),
    ADD CONSTRAINT ck_attendance_histories_staff_policy_version CHECK (staff_override_policy_version IN (1, 2, 3)),
    ADD CONSTRAINT ck_attendance_histories_previous_timed_selection CHECK (
        previous_staff_timed_selection IN ('UNDECIDED', 'PRESENT', 'LATE', 'EARLY_LEAVE', 'LATE,EARLY_LEAVE', 'ABSENT', 'EXCUSED_ABSENCE')
    ),
    ADD CONSTRAINT ck_attendance_histories_next_timed_selection CHECK (
        next_staff_timed_selection IN ('UNDECIDED', 'PRESENT', 'LATE', 'EARLY_LEAVE', 'LATE,EARLY_LEAVE', 'ABSENT', 'EXCUSED_ABSENCE')
    );
