-- Existing submissions and attendance-event references remain the append-only ledger.
ALTER TABLE attendance_report_submissions
    ADD COLUMN bundle_id BIGINT,
    ADD COLUMN bundle_revision_id BIGINT,
    ADD CONSTRAINT ck_attendance_report_bundle_identifiers CHECK (
        (bundle_id IS NULL AND bundle_revision_id IS NULL)
        OR (bundle_id IS NOT NULL AND bundle_revision_id IS NOT NULL
            AND bundle_id > 0 AND bundle_id <= bundle_revision_id AND bundle_revision_id <= id)
    );

CREATE INDEX ix_attendance_report_bundle_current
    ON attendance_report_submissions(generation_id, session_id, membership_id, bundle_revision_id DESC)
    WHERE bundle_revision_id IS NOT NULL;

CREATE UNIQUE INDEX ux_attendance_report_bundle_revision_type
    ON attendance_report_submissions(bundle_revision_id, report_type)
    WHERE bundle_revision_id IS NOT NULL;

-- Before a scope acquires a bundled report, retain its established per-type
-- legacy lookup. Afterwards, only the latest bundled revision is effective.
CREATE VIEW active_attendance_report_submissions AS
SELECT report.*
FROM attendance_report_submissions report
WHERE report.bundle_revision_id IS NOT DISTINCT FROM (
    SELECT candidate.bundle_revision_id
    FROM attendance_report_submissions candidate
    WHERE candidate.generation_id = report.generation_id
      AND candidate.session_id = report.session_id
      AND candidate.membership_id = report.membership_id
      AND candidate.bundle_revision_id IS NOT NULL
    ORDER BY candidate.bundle_revision_id DESC
    LIMIT 1
);
