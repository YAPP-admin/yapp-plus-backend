-- App membership STAFF is a single generation status, never an admin Staff account.
ALTER TABLE memberships DROP CONSTRAINT ck_memberships_joined_as;
ALTER TABLE memberships ADD CONSTRAINT ck_memberships_joined_as
    CHECK (joined_as IN ('PLAYER', 'OB', 'STAFF'));

ALTER TABLE memberships DROP CONSTRAINT ck_memberships_status;
ALTER TABLE memberships ADD CONSTRAINT ck_memberships_status
    CHECK (status IN ('PLAYER', 'OB', 'COMPLETED_MEMBER', 'DEFERRED', 'STAFF', 'WITHDRAWN'));

ALTER TABLE membership_status_histories DROP CONSTRAINT ck_membership_status_histories_previous_status;
ALTER TABLE membership_status_histories ADD CONSTRAINT ck_membership_status_histories_previous_status
    CHECK (previous_status IN ('PLAYER', 'OB', 'COMPLETED_MEMBER', 'DEFERRED', 'STAFF', 'WITHDRAWN'));

ALTER TABLE membership_status_histories DROP CONSTRAINT ck_membership_status_histories_changed_status;
ALTER TABLE membership_status_histories ADD CONSTRAINT ck_membership_status_histories_changed_status
    CHECK (changed_status IN ('PLAYER', 'OB', 'COMPLETED_MEMBER', 'DEFERRED', 'STAFF', 'WITHDRAWN'));

ALTER TABLE members DROP CONSTRAINT ck_members_role;
ALTER TABLE members ADD CONSTRAINT ck_members_role
    CHECK (role IS NULL OR role IN ('PLAYER', 'OB', 'STAFF'));

ALTER TABLE member_review_histories DROP CONSTRAINT ck_member_review_histories_role;
ALTER TABLE member_review_histories ADD CONSTRAINT ck_member_review_histories_role
    CHECK (role IS NULL OR role IN ('PLAYER', 'OB', 'STAFF'));

ALTER TABLE generation_roster_entries DROP CONSTRAINT ck_generation_roster_entries_roster_role;
ALTER TABLE generation_roster_entries ADD CONSTRAINT ck_generation_roster_entries_roster_role
    CHECK (roster_role IS NULL OR roster_role IN ('PLAYER', 'OB', 'COMPLETED_MEMBER', 'DEFERRED', 'STAFF'));

ALTER TABLE generation_roster_registration_rows DROP CONSTRAINT ck_generation_roster_registration_before_role;
ALTER TABLE generation_roster_registration_rows ADD CONSTRAINT ck_generation_roster_registration_before_role
    CHECK (before_role IS NULL OR before_role IN ('PLAYER', 'OB', 'COMPLETED_MEMBER', 'DEFERRED', 'STAFF'));

ALTER TABLE generation_roster_registration_rows DROP CONSTRAINT ck_generation_roster_registration_after_role;
ALTER TABLE generation_roster_registration_rows ADD CONSTRAINT ck_generation_roster_registration_after_role
    CHECK (after_role IS NULL OR after_role IN ('PLAYER', 'OB', 'COMPLETED_MEMBER', 'DEFERRED', 'STAFF'));

ALTER TABLE member_review_histories DROP CONSTRAINT ck_member_review_histories_roster_role_snapshot;
ALTER TABLE member_review_histories ADD CONSTRAINT ck_member_review_histories_roster_role_snapshot
    CHECK (roster_role_snapshot IS NULL OR roster_role_snapshot IN ('PLAYER', 'OB', 'COMPLETED_MEMBER', 'DEFERRED', 'STAFF'));

ALTER TABLE member_review_histories DROP CONSTRAINT ck_member_review_histories_selected_membership_status;
ALTER TABLE member_review_histories ADD CONSTRAINT ck_member_review_histories_selected_membership_status
    CHECK (selected_membership_status IS NULL OR selected_membership_status IN ('PLAYER', 'OB', 'COMPLETED_MEMBER', 'DEFERRED', 'STAFF'));

