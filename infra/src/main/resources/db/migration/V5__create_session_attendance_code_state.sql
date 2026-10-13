CREATE TABLE session_attendance_code_states (
    session_id BIGINT PRIMARY KEY,
    cohort_id BIGINT NOT NULL,
    current_code SMALLINT NOT NULL,
    revision BIGINT NOT NULL DEFAULT 1,
    first_issued_at TIMESTAMPTZ NOT NULL,
    last_issued_at TIMESTAMPTZ NOT NULL,
    last_issued_by_membership_id BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_session_attendance_code_states_session FOREIGN KEY (session_id, cohort_id)
        REFERENCES sessions (id, cohort_id),
    CONSTRAINT fk_session_attendance_code_states_last_issuer
        FOREIGN KEY (last_issued_by_membership_id, cohort_id)
        REFERENCES memberships (id, cohort_id),
    CONSTRAINT ck_session_attendance_code_states_code
        CHECK (current_code BETWEEN 1000 AND 9999),
    CONSTRAINT ck_session_attendance_code_states_revision
        CHECK (revision >= 1),
    CONSTRAINT ck_session_attendance_code_states_issue_time
        CHECK (last_issued_at >= first_issued_at)
);
