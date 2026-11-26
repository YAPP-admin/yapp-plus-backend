-- Preserve old override and score versions. Store the automatic status separately while an explicit override is active.
ALTER TABLE attendance_records
    DROP CONSTRAINT ck_attendance_records_staff_policy_version,
    ADD COLUMN staff_selected_statuses VARCHAR(80),
    ADD COLUMN staff_auto_presence_status VARCHAR(30),
    ADD CONSTRAINT ck_attendance_records_staff_policy_version CHECK (
        (staff_override_policy_version IN (1, 2) AND staff_selected_statuses IS NULL AND staff_auto_presence_status IS NULL)
        OR (staff_override_policy_version = 3 AND staff_selected_statuses IS NOT NULL
            AND staff_auto_presence_status IS NOT NULL AND staff_override_at IS NOT NULL)
    ),
    ADD CONSTRAINT ck_attendance_records_staff_selections CHECK (
        staff_selected_statuses IN ('PRESENT', 'ABSENT', 'UNEXCUSED_ABSENT')
        OR staff_selected_statuses ~ '^((UNEXCUSED_)?LATE_(ONE|THREE)_HOUR(,(UNEXCUSED_)?EARLY_LEAVE_(ONE|THREE)_HOUR)?|(UNEXCUSED_)?EARLY_LEAVE_(ONE|THREE)_HOUR)$'
    );

ALTER TABLE attendance_record_histories
    DROP CONSTRAINT ck_attendance_histories_staff_policy_version,
    ADD COLUMN previous_staff_selected_statuses VARCHAR(80),
    ADD COLUMN next_staff_selected_statuses VARCHAR(80),
    ADD CONSTRAINT ck_attendance_histories_staff_policy_version CHECK (staff_override_policy_version IN (1, 2, 3));
