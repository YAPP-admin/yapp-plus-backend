-- Keep the legacy CSV selection for rolling compatibility and persist the
-- object-shaped selections, including per-selection reasons, losslessly.
ALTER TABLE attendance_records
    ADD COLUMN staff_selected_selections JSONB,
    DROP CONSTRAINT ck_attendance_records_staff_policy_version,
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
    );

ALTER TABLE attendance_record_histories
    ADD COLUMN previous_staff_selected_selections JSONB,
    ADD COLUMN next_staff_selected_selections JSONB;

ALTER TABLE attendance_records
    ADD CONSTRAINT ck_attendance_records_staff_selected_selections CHECK (
        staff_selected_selections IS NULL OR jsonb_typeof(staff_selected_selections) = 'array'
    );

ALTER TABLE attendance_record_histories
    ADD CONSTRAINT ck_attendance_histories_staff_selected_selections CHECK (
        (previous_staff_selected_selections IS NULL OR jsonb_typeof(previous_staff_selected_selections) = 'array')
        AND (next_staff_selected_selections IS NULL OR jsonb_typeof(next_staff_selected_selections) = 'array')
    );
