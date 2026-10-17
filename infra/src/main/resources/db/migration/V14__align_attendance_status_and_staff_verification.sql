ALTER TABLE attendance_records
    DROP CONSTRAINT ck_attendance_records_presence_status,
    DROP CONSTRAINT ck_attendance_records_verification_method,
    DROP CONSTRAINT ck_attendance_records_check_in_details;
ALTER TABLE attendance_record_histories
    DROP CONSTRAINT ck_attendance_record_histories_presence_status,
    DROP CONSTRAINT ck_attendance_record_histories_verification_method,
    DROP CONSTRAINT ck_attendance_record_histories_check_in_details;

UPDATE attendance_records SET verification_method = 'STAFF' WHERE verification_method = 'ADMIN';
UPDATE attendance_record_histories SET verification_method = 'STAFF' WHERE verification_method = 'ADMIN';

ALTER TABLE attendance_records
    ADD COLUMN excused_absence_reason TEXT,
    ADD COLUMN excused_by_user_id BIGINT,
    ADD COLUMN excused_at TIMESTAMPTZ,
    ADD CONSTRAINT fk_attendance_records_excused_by_user
        FOREIGN KEY (excused_by_user_id) REFERENCES users (id),
    ADD CONSTRAINT ck_attendance_records_presence_status
        CHECK (presence_status IN ('UNDECIDED', 'PRESENT', 'ABSENT', 'EXCUSED_ABSENCE')),
    ADD CONSTRAINT ck_attendance_records_verification_method
        CHECK (verification_method IS NULL OR verification_method IN ('CODE', 'STAFF')),
    ADD CONSTRAINT ck_attendance_records_state_details CHECK (
        (
            presence_status = 'PRESENT'
            AND checked_in_at IS NOT NULL
            AND verification_method IS NOT NULL
            AND excused_absence_reason IS NULL
            AND excused_by_user_id IS NULL
            AND excused_at IS NULL
        )
        OR
        (
            presence_status IN ('UNDECIDED', 'ABSENT')
            AND checked_in_at IS NULL
            AND verification_method IS NULL
            AND excused_absence_reason IS NULL
            AND excused_by_user_id IS NULL
            AND excused_at IS NULL
        )
        OR
        (
            presence_status = 'EXCUSED_ABSENCE'
            AND checked_in_at IS NULL
            AND verification_method IS NULL
            AND excused_absence_reason IS NOT NULL
            AND BTRIM(excused_absence_reason) <> ''
            AND CHAR_LENGTH(excused_absence_reason) <= 2000
            AND excused_by_user_id IS NOT NULL
            AND excused_at IS NOT NULL
        )
    );

ALTER TABLE attendance_record_histories
    ADD COLUMN excused_absence_reason TEXT,
    ADD COLUMN excused_by_user_id BIGINT,
    ADD COLUMN excused_at TIMESTAMPTZ,
    ADD CONSTRAINT fk_attendance_record_histories_excused_by_user
        FOREIGN KEY (excused_by_user_id) REFERENCES users (id),
    ADD CONSTRAINT ck_attendance_record_histories_presence_status
        CHECK (presence_status IN ('UNDECIDED', 'PRESENT', 'ABSENT', 'EXCUSED_ABSENCE')),
    ADD CONSTRAINT ck_attendance_record_histories_verification_method
        CHECK (verification_method IS NULL OR verification_method IN ('CODE', 'STAFF')),
    ADD CONSTRAINT ck_attendance_record_histories_state_details CHECK (
        (
            presence_status = 'PRESENT'
            AND checked_in_at IS NOT NULL
            AND verification_method IS NOT NULL
            AND excused_absence_reason IS NULL
            AND excused_by_user_id IS NULL
            AND excused_at IS NULL
        )
        OR
        (
            presence_status IN ('UNDECIDED', 'ABSENT')
            AND checked_in_at IS NULL
            AND verification_method IS NULL
            AND excused_absence_reason IS NULL
            AND excused_by_user_id IS NULL
            AND excused_at IS NULL
        )
        OR
        (
            presence_status = 'EXCUSED_ABSENCE'
            AND checked_in_at IS NULL
            AND verification_method IS NULL
            AND excused_absence_reason IS NOT NULL
            AND BTRIM(excused_absence_reason) <> ''
            AND CHAR_LENGTH(excused_absence_reason) <= 2000
            AND excused_by_user_id IS NOT NULL
            AND excused_at IS NOT NULL
        )
    );

CREATE UNIQUE INDEX uk_attendance_records_excused_absence_membership_generation
    ON attendance_records (membership_id, generation_id)
    WHERE presence_status = 'EXCUSED_ABSENCE';
