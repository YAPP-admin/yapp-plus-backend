ALTER TABLE attendance_records
    DROP CONSTRAINT IF EXISTS ck_attendance_records_presence_status,
    DROP CONSTRAINT IF EXISTS ck_attendance_records_state_details;

ALTER TABLE attendance_records
    ADD CONSTRAINT ck_attendance_records_presence_status
        CHECK (presence_status IN ('UNDECIDED', 'PRESENT', 'LATE_ONE_HOUR', 'LATE_THREE_HOUR', 'ABSENT', 'EXCUSED_ABSENCE')),
    ADD CONSTRAINT ck_attendance_records_state_details CHECK (
        (presence_status = 'UNDECIDED' AND checked_in_at IS NULL AND verification_method IS NULL)
        OR
        (presence_status IN ('PRESENT', 'LATE_ONE_HOUR', 'LATE_THREE_HOUR') AND checked_in_at IS NOT NULL AND verification_method IS NOT NULL)
        OR
        (presence_status = 'ABSENT' AND ((checked_in_at IS NULL AND verification_method IS NULL) OR (checked_in_at IS NOT NULL AND verification_method IS NOT NULL)))
        OR
        (presence_status = 'EXCUSED_ABSENCE' AND checked_in_at IS NULL AND verification_method IS NULL)
    );

ALTER TABLE attendance_record_histories
    DROP CONSTRAINT IF EXISTS ck_attendance_record_histories_presence_status,
    DROP CONSTRAINT IF EXISTS ck_attendance_record_histories_state_details;

ALTER TABLE attendance_record_histories
    ADD CONSTRAINT ck_attendance_record_histories_presence_status
        CHECK (presence_status IN ('UNDECIDED', 'PRESENT', 'LATE_ONE_HOUR', 'LATE_THREE_HOUR', 'ABSENT', 'EXCUSED_ABSENCE')),
    ADD CONSTRAINT ck_attendance_record_histories_state_details CHECK (
        (presence_status = 'UNDECIDED' AND checked_in_at IS NULL AND verification_method IS NULL)
        OR
        (presence_status IN ('PRESENT', 'LATE_ONE_HOUR', 'LATE_THREE_HOUR') AND checked_in_at IS NOT NULL AND verification_method IS NOT NULL)
        OR
        (presence_status = 'ABSENT' AND ((checked_in_at IS NULL AND verification_method IS NULL) OR (checked_in_at IS NOT NULL AND verification_method IS NOT NULL)))
        OR
        (presence_status = 'EXCUSED_ABSENCE' AND checked_in_at IS NULL AND verification_method IS NULL)
    );
