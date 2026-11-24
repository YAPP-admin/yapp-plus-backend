ALTER TABLE membership_admin_changes DROP CONSTRAINT ck_membership_admin_changes_field;
ALTER TABLE membership_admin_changes ADD CONSTRAINT ck_membership_admin_changes_field
    CHECK (field_name IN ('POSITION', 'STATUS', 'GENERATION_ADDED'));
