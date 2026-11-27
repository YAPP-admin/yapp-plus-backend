ALTER TABLE generation_staff
    DROP CONSTRAINT uk_generation_staff_user_generation;

DROP INDEX ix_generation_staff_user_active;

CREATE UNIQUE INDEX uk_generation_staff_user_generation_active
    ON generation_staff (user_id, generation_id)
    WHERE revoked_at IS NULL;

CREATE INDEX ix_generation_staff_user_generation_history
    ON generation_staff (user_id, generation_id, granted_at DESC);
