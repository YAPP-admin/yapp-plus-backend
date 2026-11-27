ALTER TABLE posts
    ADD COLUMN deleted_at TIMESTAMPTZ,
    ADD COLUMN deleted_by_staff_id BIGINT,
    ADD CONSTRAINT fk_posts_deleted_by_staff FOREIGN KEY (deleted_by_staff_id) REFERENCES staff (id),
    ADD CONSTRAINT ck_posts_deletion_actor CHECK ((deleted_at IS NULL) = (deleted_by_staff_id IS NULL));

CREATE TABLE post_image_deletion_jobs (
    storage_key VARCHAR(1024) PRIMARY KEY,
    post_id BIGINT NOT NULL REFERENCES posts (id),
    upload_expires_at TIMESTAMPTZ NOT NULL,
    next_check_at TIMESTAMPTZ NOT NULL,
    claimed_at TIMESTAMPTZ,
    attempt_count INTEGER NOT NULL DEFAULT 0,
    last_checked_at TIMESTAMPTZ,
    last_error_at TIMESTAMPTZ,
    CONSTRAINT ck_post_image_deletion_attempts CHECK (attempt_count >= 0)
);

CREATE INDEX ix_post_image_deletion_jobs_due ON post_image_deletion_jobs (next_check_at, storage_key);
CREATE INDEX ix_posts_active_generation_published ON posts (generation_id, published_at DESC, id DESC)
    WHERE deleted_at IS NULL;
