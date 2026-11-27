ALTER TABLE members ADD COLUMN review_source VARCHAR(20);
ALTER TABLE member_review_histories ADD COLUMN review_source VARCHAR(20);

UPDATE members SET review_source = 'STAFF' WHERE review_status IN ('APPROVED', 'REJECTED');
UPDATE member_review_histories SET review_source = 'STAFF'
WHERE event_type IN ('APPROVED_WITH_ROSTER', 'APPROVED_MANUALLY', 'REJECTED');

ALTER TABLE members DROP CONSTRAINT ck_members_review_state;
ALTER TABLE members ADD CONSTRAINT ck_members_review_state CHECK ((
    (review_status = 'PENDING' AND review_source IS NULL AND role IS NULL
        AND reviewed_by_staff_id IS NULL AND reviewed_at IS NULL AND rejection_reason IS NULL)
    OR (review_status = 'APPROVED' AND review_source = 'STAFF' AND role IS NOT NULL
        AND reviewed_by_staff_id IS NOT NULL AND reviewed_at IS NOT NULL AND rejection_reason IS NULL)
    OR (review_status = 'APPROVED' AND review_source = 'AUTOMATIC' AND role IS NOT NULL
        AND reviewed_by_staff_id IS NULL AND reviewed_at IS NOT NULL AND rejection_reason IS NULL)
    OR (review_status = 'REJECTED' AND review_source = 'STAFF'
        AND reviewed_by_staff_id IS NOT NULL AND reviewed_at IS NOT NULL AND rejection_reason IS NOT NULL)
) IS TRUE);

ALTER TABLE member_review_histories DROP CONSTRAINT ck_member_review_histories_event;
ALTER TABLE member_review_histories ADD CONSTRAINT ck_member_review_histories_event CHECK (
    event_type IN ('QUEUED_AFTER_SIGNUP', 'APPROVED_WITH_ROSTER', 'APPROVED_MANUALLY',
        'AUTO_APPROVED_WITH_ROSTER', 'REJECTED')
);
ALTER TABLE member_review_histories ADD CONSTRAINT ck_member_review_histories_source CHECK ((
    (event_type = 'QUEUED_AFTER_SIGNUP' AND review_source IS NULL AND reviewed_by_staff_id IS NULL)
    OR (event_type IN ('APPROVED_WITH_ROSTER', 'APPROVED_MANUALLY', 'REJECTED')
        AND review_source = 'STAFF' AND reviewed_by_staff_id IS NOT NULL)
    OR (event_type = 'AUTO_APPROVED_WITH_ROSTER' AND review_source = 'AUTOMATIC'
        AND reviewed_by_staff_id IS NULL AND generation_id IS NOT NULL AND roster_entry_id IS NOT NULL
        AND role IS NOT NULL AND roster_role_snapshot IS NOT NULL
        AND selected_membership_status IS NOT NULL AND position IS NOT NULL)
) IS TRUE);
