DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM members WHERE position IS NOT NULL) THEN
        RAISE EXCEPTION 'V16 cannot move non-null Member Position without a generation-specific audit';
    END IF;
END $$;

ALTER TABLE memberships
    ADD COLUMN position VARCHAR(20),
    ADD CONSTRAINT ck_memberships_position CHECK (
        position IS NULL OR position IN ('PM', 'DESIGN', 'ANDROID', 'IOS', 'WEB', 'MOBILE', 'SERVER', 'AI_NATIVE')
    );

ALTER TABLE members
    DROP CONSTRAINT ck_members_position,
    DROP COLUMN position;
