ALTER TABLE cohorts RENAME TO generations;
ALTER TABLE cohort_roster_entries RENAME TO generation_roster_entries;

ALTER SEQUENCE cohorts_id_seq RENAME TO generations_id_seq;
ALTER SEQUENCE cohort_roster_entries_id_seq RENAME TO generation_roster_entries_id_seq;

ALTER TABLE memberships RENAME COLUMN cohort_id TO generation_id;
ALTER TABLE sessions RENAME COLUMN cohort_id TO generation_id;
ALTER TABLE attendance_records RENAME COLUMN cohort_id TO generation_id;
ALTER TABLE attendance_record_histories RENAME COLUMN cohort_id TO generation_id;
ALTER TABLE attendance_reports RENAME COLUMN cohort_id TO generation_id;
ALTER TABLE attendance_report_histories RENAME COLUMN cohort_id TO generation_id;
ALTER TABLE audience_sets RENAME COLUMN owner_cohort_id TO owner_generation_id;
ALTER TABLE posts RENAME COLUMN cohort_id TO generation_id;
ALTER TABLE assignment_post_details RENAME COLUMN cohort_id TO generation_id;
ALTER TABLE generation_roster_entries RENAME COLUMN cohort_id TO generation_id;
ALTER TABLE membership_applications RENAME COLUMN cohort_id TO generation_id;
ALTER TABLE session_attendance_code_states RENAME COLUMN cohort_id TO generation_id;
ALTER TABLE member_review_histories RENAME COLUMN cohort_id TO generation_id;

UPDATE audience_role_targets SET target_scope = 'GENERATION' WHERE target_scope = 'COHORT';
ALTER TABLE audience_role_targets DROP CONSTRAINT ck_audience_role_targets_scope;
ALTER TABLE audience_role_targets
    ADD CONSTRAINT ck_audience_role_targets_scope CHECK (target_scope IN ('GENERATION', 'GLOBAL'));

ALTER TABLE generations RENAME CONSTRAINT cohorts_pkey TO generations_pkey;
ALTER TABLE generations RENAME CONSTRAINT uk_cohorts_number TO uk_generations_number;
ALTER TABLE generations RENAME CONSTRAINT ck_cohorts_number_positive TO ck_generations_number_positive;
ALTER TABLE generations RENAME CONSTRAINT ck_cohorts_name_not_blank TO ck_generations_name_not_blank;
ALTER TABLE generations RENAME CONSTRAINT ck_cohorts_activity_period TO ck_generations_activity_period;

ALTER TABLE memberships RENAME CONSTRAINT fk_memberships_cohort TO fk_memberships_generation;
ALTER TABLE memberships RENAME CONSTRAINT uk_memberships_user_cohort TO uk_memberships_user_generation;
ALTER TABLE memberships RENAME CONSTRAINT uk_memberships_id_cohort TO uk_memberships_id_generation;
ALTER TABLE memberships RENAME CONSTRAINT uk_memberships_id_user_cohort TO uk_memberships_id_user_generation;

ALTER TABLE sessions RENAME CONSTRAINT fk_sessions_cohort TO fk_sessions_generation;
ALTER TABLE sessions RENAME CONSTRAINT uk_sessions_id_cohort TO uk_sessions_id_generation;
ALTER TABLE attendance_records RENAME CONSTRAINT uk_attendance_records_id_cohort TO uk_attendance_records_id_generation;
ALTER TABLE attendance_reports RENAME CONSTRAINT uk_attendance_reports_id_cohort TO uk_attendance_reports_id_generation;

ALTER TABLE audience_sets RENAME CONSTRAINT fk_audience_sets_cohort TO fk_audience_sets_generation;
ALTER TABLE audience_sets RENAME CONSTRAINT uk_audience_sets_id_cohort TO uk_audience_sets_id_generation;
ALTER TABLE posts RENAME CONSTRAINT fk_posts_cohort TO fk_posts_generation;
ALTER TABLE posts RENAME CONSTRAINT uk_posts_id_cohort TO uk_posts_id_generation;

ALTER TABLE generation_roster_entries
    RENAME CONSTRAINT cohort_roster_entries_pkey TO generation_roster_entries_pkey;
ALTER TABLE generation_roster_entries
    RENAME CONSTRAINT fk_cohort_roster_entries_cohort TO fk_generation_roster_entries_generation;
ALTER TABLE generation_roster_entries
    RENAME CONSTRAINT fk_cohort_roster_entries_registered_by_user TO fk_generation_roster_entries_registered_by_user;
ALTER TABLE generation_roster_entries
    RENAME CONSTRAINT uk_cohort_roster_entries_cohort_phone TO uk_generation_roster_entries_generation_phone;
ALTER TABLE generation_roster_entries
    RENAME CONSTRAINT uk_cohort_roster_entries_id_cohort TO uk_generation_roster_entries_id_generation;
ALTER TABLE generation_roster_entries
    RENAME CONSTRAINT ck_cohort_roster_entries_name_not_blank TO ck_generation_roster_entries_name_not_blank;
ALTER TABLE generation_roster_entries
    RENAME CONSTRAINT ck_cohort_roster_entries_phone_e164 TO ck_generation_roster_entries_phone_e164;
ALTER TABLE generation_roster_entries
    RENAME CONSTRAINT ck_cohort_roster_entries_status TO ck_generation_roster_entries_status;
ALTER TABLE generation_roster_entries
    RENAME CONSTRAINT ck_cohort_roster_entries_state TO ck_generation_roster_entries_state;
ALTER TABLE generation_roster_entries
    RENAME CONSTRAINT ck_cohort_roster_entries_position TO ck_generation_roster_entries_position;

ALTER TABLE membership_applications
    RENAME CONSTRAINT fk_membership_applications_cohort TO fk_membership_applications_generation;
ALTER TABLE member_review_histories
    RENAME CONSTRAINT fk_member_review_histories_cohort TO fk_member_review_histories_generation;

ALTER INDEX ix_memberships_cohort_status RENAME TO ix_memberships_generation_status;
ALTER INDEX ix_sessions_cohort_starts_at RENAME TO ix_sessions_generation_starts_at;
ALTER INDEX ix_sessions_active_cohort_starts_at RENAME TO ix_sessions_active_generation_starts_at;
ALTER INDEX ix_posts_cohort_published_at RENAME TO ix_posts_generation_published_at;
ALTER INDEX ix_cohort_roster_entries_cohort_status RENAME TO ix_generation_roster_entries_generation_status;
ALTER INDEX uk_membership_applications_active_user_cohort RENAME TO uk_membership_applications_active_user_generation;
ALTER INDEX ix_membership_applications_cohort_pending RENAME TO ix_membership_applications_generation_pending;
ALTER INDEX uk_memberships_member_cohort RENAME TO uk_memberships_member_generation;

CREATE OR REPLACE FUNCTION prevent_membership_staff_overlap()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    PERFORM pg_advisory_xact_lock(NEW.user_id);
    IF EXISTS (
        SELECT 1 FROM generation_staff
        WHERE user_id = NEW.user_id
          AND generation_id = NEW.generation_id
          AND revoked_at IS NULL
    ) THEN
        RAISE EXCEPTION 'A user cannot have Membership and GenerationStaff for the same generation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE OR REPLACE FUNCTION prevent_staff_membership_overlap()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    PERFORM pg_advisory_xact_lock(NEW.user_id);
    IF NEW.revoked_at IS NULL AND EXISTS (
        SELECT 1 FROM memberships
        WHERE user_id = NEW.user_id
          AND generation_id = NEW.generation_id
    ) THEN
        RAISE EXCEPTION 'A user cannot have Membership and GenerationStaff for the same generation';
    END IF;
    RETURN NEW;
END;
$$;
