ALTER TABLE attendance_records
    ALTER COLUMN presence_status TYPE VARCHAR(30),
    DROP CONSTRAINT ck_attendance_records_presence_status,
    ADD CONSTRAINT ck_attendance_records_presence_status
        CHECK (presence_status IN ('UNDECIDED', 'PRESENT', 'LATE_ONE_HOUR', 'LATE_THREE_HOUR',
                                   'EARLY_LEAVE', 'EARLY_LEAVE_ONE_HOUR', 'EARLY_LEAVE_THREE_HOUR',
                                   'ABSENT', 'EXCUSED_ABSENCE'));

ALTER TABLE attendance_record_histories
    ALTER COLUMN presence_status TYPE VARCHAR(30),
    DROP CONSTRAINT ck_attendance_record_histories_presence_status,
    ADD CONSTRAINT ck_attendance_record_histories_presence_status
        CHECK (presence_status IN ('UNDECIDED', 'PRESENT', 'LATE_ONE_HOUR', 'LATE_THREE_HOUR',
                                   'EARLY_LEAVE', 'EARLY_LEAVE_ONE_HOUR', 'EARLY_LEAVE_THREE_HOUR',
                                   'ABSENT', 'EXCUSED_ABSENCE'));
