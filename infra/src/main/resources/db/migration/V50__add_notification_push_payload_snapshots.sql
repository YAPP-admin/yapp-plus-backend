-- Additive: existing jobs retain NULL snapshots and their legacy payload/navigation.
ALTER TABLE notification_jobs
    ADD COLUMN push_title VARCHAR(200),
    ADD COLUMN push_body VARCHAR(1000),
    ADD COLUMN navigation_target VARCHAR(30),
    ADD CONSTRAINT ck_notification_jobs_push_snapshot CHECK (
        (push_title IS NULL AND push_body IS NULL AND navigation_target IS NULL)
        OR (push_title IS NOT NULL AND push_body IS NOT NULL AND navigation_target IS NOT NULL
            AND char_length(btrim(push_title)) > 0
            AND navigation_target IN ('NOTIFICATION_LIST','HOME','POST_DETAIL','SESSION_SCHEDULE','SETTLEMENT','AFTERPARTY_DETAIL'))
    );
ALTER TABLE post_push_jobs
    ADD COLUMN push_heading_at_publish VARCHAR(100),
    ADD COLUMN push_body_at_publish VARCHAR(1000),
    ADD CONSTRAINT ck_post_push_jobs_payload_snapshot CHECK (
        (push_heading_at_publish IS NULL AND push_body_at_publish IS NULL)
        OR (push_heading_at_publish IS NOT NULL AND push_body_at_publish IS NOT NULL
            AND char_length(btrim(push_heading_at_publish)) > 0)
    );
