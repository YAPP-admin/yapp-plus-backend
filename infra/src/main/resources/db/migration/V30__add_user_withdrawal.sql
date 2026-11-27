ALTER TABLE users ADD COLUMN deleted_at TIMESTAMPTZ;

ALTER TABLE users
    ALTER COLUMN name DROP NOT NULL,
    ALTER COLUMN phone_number DROP NOT NULL,
    ALTER COLUMN oidc_subject DROP NOT NULL;

ALTER TABLE users DROP CONSTRAINT uk_users_phone_number;
ALTER TABLE users DROP CONSTRAINT uk_users_oidc_provider_subject;
CREATE UNIQUE INDEX uk_users_active_phone_number ON users (phone_number) WHERE deleted_at IS NULL;
CREATE UNIQUE INDEX uk_users_active_oidc_provider_subject ON users (oidc_provider, oidc_subject) WHERE deleted_at IS NULL;

ALTER TABLE membership_applications
    ALTER COLUMN applied_name DROP NOT NULL,
    ALTER COLUMN applied_phone_number DROP NOT NULL;

ALTER TABLE generation_roster_entries
    ALTER COLUMN name DROP NOT NULL,
    ALTER COLUMN phone_number DROP NOT NULL;

ALTER TABLE post_recipients ALTER COLUMN name_at_publish DROP NOT NULL;
ALTER TABLE team_attendance_photo_members ALTER COLUMN user_name DROP NOT NULL;
