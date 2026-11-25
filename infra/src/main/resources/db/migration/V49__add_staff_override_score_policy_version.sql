ALTER TABLE attendance_records
    ADD COLUMN staff_override_policy_version SMALLINT NOT NULL DEFAULT 1,
    ADD CONSTRAINT ck_attendance_records_staff_policy_version
        CHECK (staff_override_policy_version IN (1, 2));

-- Old history has no recoverable override snapshot: keep it NULL rather than infer it.
ALTER TABLE attendance_record_histories
    ADD COLUMN staff_override_policy_version SMALLINT NOT NULL DEFAULT 1,
    ADD COLUMN staff_override_status VARCHAR(30),
    ADD CONSTRAINT ck_attendance_histories_staff_policy_version
        CHECK (staff_override_policy_version IN (1, 2)),
    ADD CONSTRAINT ck_attendance_histories_staff_override_status CHECK (
        staff_override_status IN ('UNDECIDED', 'PRESENT', 'LATE_ONE_HOUR', 'LATE_THREE_HOUR',
            'EARLY_LEAVE', 'EARLY_LEAVE_ONE_HOUR', 'EARLY_LEAVE_THREE_HOUR', 'ABSENT', 'EXCUSED_ABSENCE')
    );
