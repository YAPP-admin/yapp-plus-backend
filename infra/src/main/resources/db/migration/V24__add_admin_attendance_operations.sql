ALTER TABLE attendance_records
    ADD COLUMN staff_override_status VARCHAR(30),
    ADD COLUMN staff_override_reason VARCHAR(500),
    ADD COLUMN staff_override_by_user_id BIGINT REFERENCES users(id),
    ADD COLUMN staff_override_at TIMESTAMPTZ,
    ADD COLUMN badge_verified_by_user_id BIGINT REFERENCES users(id),
    ADD COLUMN badge_verified_at TIMESTAMPTZ,
    ADD COLUMN score_delta INTEGER,
    ADD COLUMN score_calculated_at TIMESTAMPTZ,
    ADD COLUMN close_generated_at TIMESTAMPTZ,
    ADD COLUMN early_leave_at TIMESTAMPTZ;

ALTER TABLE attendance_records DROP CONSTRAINT IF EXISTS ck_attendance_records_presence_status;
ALTER TABLE attendance_records DROP CONSTRAINT IF EXISTS ck_attendance_records_state_details;
ALTER TABLE attendance_records ADD CONSTRAINT ck_attendance_records_presence_status
    CHECK (presence_status IN ('UNDECIDED', 'PRESENT', 'LATE_ONE_HOUR', 'LATE_THREE_HOUR', 'EARLY_LEAVE', 'ABSENT', 'EXCUSED_ABSENCE'));

ALTER TABLE attendance_record_histories DROP CONSTRAINT IF EXISTS ck_attendance_record_histories_presence_status;
ALTER TABLE attendance_record_histories DROP CONSTRAINT IF EXISTS ck_attendance_record_histories_state_details;
ALTER TABLE attendance_record_histories ADD CONSTRAINT ck_attendance_record_histories_presence_status
    CHECK (presence_status IN ('UNDECIDED', 'PRESENT', 'LATE_ONE_HOUR', 'LATE_THREE_HOUR', 'EARLY_LEAVE', 'ABSENT', 'EXCUSED_ABSENCE'));

CREATE INDEX ix_attendance_records_session_membership_cursor
    ON attendance_records(session_id, membership_id);
