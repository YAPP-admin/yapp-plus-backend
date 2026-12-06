-- Apply only after all API and worker instances have stopped reading the legacy report schema.
-- PostgreSQL and Flyway execute this migration in one transaction.
SET LOCAL lock_timeout = '5s';

LOCK TABLE attendance_report_history_items IN ACCESS EXCLUSIVE MODE;
LOCK TABLE attendance_report_histories IN ACCESS EXCLUSIVE MODE;
LOCK TABLE attendance_report_items IN ACCESS EXCLUSIVE MODE;
LOCK TABLE attendance_reports IN ACCESS EXCLUSIVE MODE;

DO $legacy_reports_empty$
BEGIN
    IF EXISTS (SELECT 1 FROM attendance_report_history_items)
       OR EXISTS (SELECT 1 FROM attendance_report_histories)
       OR EXISTS (SELECT 1 FROM attendance_report_items)
       OR EXISTS (SELECT 1 FROM attendance_reports) THEN
        RAISE EXCEPTION 'Legacy attendance report tables contain data; migration V51 aborted';
    END IF;
END
$legacy_reports_empty$;

DROP TABLE attendance_report_history_items;
DROP TABLE attendance_report_histories;
DROP TABLE attendance_report_items;
DROP TABLE attendance_reports;
