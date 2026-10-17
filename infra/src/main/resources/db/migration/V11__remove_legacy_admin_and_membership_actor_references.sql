DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM members WHERE role = 'ADMIN')
        OR EXISTS (SELECT 1 FROM member_review_histories WHERE role = 'ADMIN')
        OR EXISTS (SELECT 1 FROM memberships WHERE is_admin)
        OR EXISTS (SELECT 1 FROM audience_role_targets WHERE membership_role = 'ADMIN') THEN
        RAISE EXCEPTION 'V11 cannot migrate legacy ADMIN data without an explicit audit';
    END IF;

    IF EXISTS (SELECT 1 FROM cohort_roster_entries)
        OR EXISTS (SELECT 1 FROM membership_applications)
        OR EXISTS (SELECT 1 FROM session_attendance_code_states)
        OR EXISTS (SELECT 1 FROM audience_sets)
        OR EXISTS (SELECT 1 FROM posts)
        OR EXISTS (SELECT 1 FROM attendance_record_histories)
        OR EXISTS (SELECT 1 FROM attendance_reports WHERE assigned_by_membership_id IS NOT NULL)
        OR EXISTS (SELECT 1 FROM attendance_report_histories) THEN
        RAISE EXCEPTION 'V11 requires empty operational actor references; no automatic Membership-to-User backfill is allowed';
    END IF;
END;
$$;

ALTER TABLE members DROP CONSTRAINT ck_members_role;
ALTER TABLE members
    ADD CONSTRAINT ck_members_role CHECK (role IS NULL OR role IN ('PLAYER', 'OB'));

ALTER TABLE member_review_histories DROP CONSTRAINT ck_member_review_histories_role;
ALTER TABLE member_review_histories
    ADD CONSTRAINT ck_member_review_histories_role CHECK (role IS NULL OR role IN ('PLAYER', 'OB'));

ALTER TABLE audience_role_targets DROP CONSTRAINT ck_audience_role_targets_role;
ALTER TABLE audience_role_targets
    ADD CONSTRAINT ck_audience_role_targets_role
        CHECK (membership_role IN ('PLAYER', 'OB', 'COMPLETED_MEMBER', 'DEFERRED', 'WITHDRAWN'));

ALTER TABLE memberships DROP COLUMN is_admin;

ALTER TABLE cohort_roster_entries
    DROP CONSTRAINT fk_cohort_roster_entries_registered_by;
ALTER TABLE cohort_roster_entries
    RENAME COLUMN registered_by_membership_id TO registered_by_user_id;
ALTER TABLE cohort_roster_entries
    ADD CONSTRAINT fk_cohort_roster_entries_registered_by_user
        FOREIGN KEY (registered_by_user_id) REFERENCES users (id);

ALTER TABLE membership_applications
    DROP CONSTRAINT fk_membership_applications_reviewed_by;
ALTER TABLE membership_applications
    RENAME COLUMN reviewed_by_membership_id TO reviewed_by_user_id;
ALTER TABLE membership_applications
    ADD CONSTRAINT fk_membership_applications_reviewed_by_user
        FOREIGN KEY (reviewed_by_user_id) REFERENCES users (id);

ALTER TABLE session_attendance_code_states
    DROP CONSTRAINT fk_session_attendance_code_states_last_issuer;
ALTER TABLE session_attendance_code_states
    RENAME COLUMN last_issued_by_membership_id TO last_issued_by_user_id;
ALTER TABLE session_attendance_code_states
    ADD CONSTRAINT fk_session_attendance_code_states_last_issuer_user
        FOREIGN KEY (last_issued_by_user_id) REFERENCES users (id);

ALTER TABLE audience_sets DROP CONSTRAINT fk_audience_sets_created_by;
ALTER TABLE audience_sets
    RENAME COLUMN created_by_membership_id TO created_by_user_id;
ALTER TABLE audience_sets
    ADD CONSTRAINT fk_audience_sets_created_by_user
        FOREIGN KEY (created_by_user_id) REFERENCES users (id);

ALTER TABLE posts DROP CONSTRAINT fk_posts_author;
ALTER TABLE posts RENAME COLUMN author_membership_id TO author_user_id;
ALTER TABLE posts
    ADD CONSTRAINT fk_posts_author_user FOREIGN KEY (author_user_id) REFERENCES users (id);

ALTER TABLE attendance_record_histories
    DROP CONSTRAINT fk_attendance_record_histories_changed_by;
ALTER TABLE attendance_record_histories
    RENAME COLUMN changed_by_membership_id TO changed_by_user_id;
ALTER TABLE attendance_record_histories
    ADD CONSTRAINT fk_attendance_record_histories_changed_by_user
        FOREIGN KEY (changed_by_user_id) REFERENCES users (id);

ALTER TABLE attendance_reports
    DROP CONSTRAINT fk_attendance_reports_assigned_by;
ALTER TABLE attendance_reports
    RENAME COLUMN assigned_by_membership_id TO assigned_by_user_id;
ALTER TABLE attendance_reports
    ADD CONSTRAINT fk_attendance_reports_assigned_by_user
        FOREIGN KEY (assigned_by_user_id) REFERENCES users (id);

ALTER TABLE attendance_report_histories
    DROP CONSTRAINT fk_attendance_report_histories_assigned_by,
    DROP CONSTRAINT fk_attendance_report_histories_changed_by;
ALTER TABLE attendance_report_histories
    RENAME COLUMN assigned_by_membership_id TO assigned_by_user_id;
ALTER TABLE attendance_report_histories
    RENAME COLUMN changed_by_membership_id TO changed_by_user_id;
ALTER TABLE attendance_report_histories
    ADD CONSTRAINT fk_attendance_report_histories_assigned_by_user
        FOREIGN KEY (assigned_by_user_id) REFERENCES users (id),
    ADD CONSTRAINT fk_attendance_report_histories_changed_by_user
        FOREIGN KEY (changed_by_user_id) REFERENCES users (id);
