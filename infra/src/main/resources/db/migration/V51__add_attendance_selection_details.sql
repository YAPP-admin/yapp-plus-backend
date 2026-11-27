-- Keep the legacy CSV selection for rolling compatibility and persist the
-- object-shaped selections, including per-selection reasons, losslessly.
ALTER TABLE attendance_records
    ADD COLUMN staff_selected_selections JSONB,
    DROP CONSTRAINT ck_attendance_records_staff_policy_version,
    DROP CONSTRAINT IF EXISTS ck_attendance_records_state_details,
    ADD CONSTRAINT ck_attendance_records_staff_policy_version CHECK (
        (staff_override_policy_version IN (1, 2)
            AND staff_selected_statuses IS NULL
            AND staff_auto_presence_status IS NULL
            AND staff_selected_selections IS NULL)
        OR (staff_override_policy_version = 3
            AND staff_selected_statuses IS NOT NULL
            AND staff_auto_presence_status IS NOT NULL
            AND staff_override_at IS NOT NULL
            AND (staff_selected_selections IS NULL OR jsonb_typeof(staff_selected_selections) = 'array'))
    ),
    ADD CONSTRAINT ck_attendance_records_state_details CHECK (
        staff_override_policy_version = 3
        OR (
            (presence_status = 'UNDECIDED' AND checked_in_at IS NULL AND verification_method IS NULL)
            OR (presence_status IN ('PRESENT', 'LATE_ONE_HOUR', 'LATE_THREE_HOUR', 'EARLY_LEAVE',
                                    'EARLY_LEAVE_ONE_HOUR', 'EARLY_LEAVE_THREE_HOUR')
                AND checked_in_at IS NOT NULL AND verification_method IS NOT NULL)
            OR (presence_status = 'ABSENT'
                AND ((checked_in_at IS NULL AND verification_method IS NULL)
                     OR (checked_in_at IS NOT NULL AND verification_method IS NOT NULL)))
            OR (presence_status = 'EXCUSED_ABSENCE' AND checked_in_at IS NULL AND verification_method IS NULL)
        )
    );

ALTER TABLE attendance_record_histories
    ADD COLUMN previous_staff_selected_selections JSONB,
    ADD COLUMN next_staff_selected_selections JSONB,
    DROP CONSTRAINT IF EXISTS ck_attendance_record_histories_state_details,
    ADD CONSTRAINT ck_attendance_record_histories_state_details CHECK (
        staff_override_policy_version = 3
        OR (
            (presence_status = 'UNDECIDED' AND checked_in_at IS NULL AND verification_method IS NULL)
            OR (presence_status IN ('PRESENT', 'LATE_ONE_HOUR', 'LATE_THREE_HOUR', 'EARLY_LEAVE',
                                    'EARLY_LEAVE_ONE_HOUR', 'EARLY_LEAVE_THREE_HOUR')
                AND checked_in_at IS NOT NULL AND verification_method IS NOT NULL)
            OR (presence_status = 'ABSENT'
                AND ((checked_in_at IS NULL AND verification_method IS NULL)
                     OR (checked_in_at IS NOT NULL AND verification_method IS NOT NULL)))
            OR (presence_status = 'EXCUSED_ABSENCE' AND checked_in_at IS NULL AND verification_method IS NULL)
        )
    );

ALTER TABLE attendance_records
    ADD CONSTRAINT ck_attendance_records_staff_selected_selections CHECK (
        staff_selected_selections IS NULL OR jsonb_typeof(staff_selected_selections) = 'array'
    );

ALTER TABLE attendance_record_histories
    ADD CONSTRAINT ck_attendance_histories_staff_selected_selections CHECK (
        (previous_staff_selected_selections IS NULL OR jsonb_typeof(previous_staff_selected_selections) = 'array')
        AND (next_staff_selected_selections IS NULL OR jsonb_typeof(next_staff_selected_selections) = 'array')
    );
