ALTER TABLE notification_recipients
    ALTER COLUMN job_id DROP NOT NULL,
    ADD COLUMN post_id BIGINT REFERENCES posts(id),
    ADD COLUMN content_at_create VARCHAR(120),
    ADD CONSTRAINT ck_notification_recipients_source CHECK (
        (job_id IS NOT NULL AND post_id IS NULL AND content_at_create IS NULL)
        OR (job_id IS NULL AND post_id IS NOT NULL AND content_at_create IS NOT NULL)
    );

CREATE UNIQUE INDEX uk_notification_recipients_post_user
    ON notification_recipients (post_id, user_id)
    WHERE post_id IS NOT NULL;
