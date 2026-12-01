ALTER TABLE attendance_records
    ADD COLUMN retroactively_registered BOOLEAN NOT NULL DEFAULT FALSE;
