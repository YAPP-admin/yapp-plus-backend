DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM posts) THEN
        RAISE EXCEPTION 'V18 requires an explicit legacy post recipient audit before migration';
    END IF;
END $$;

INSERT INTO post_categories (code, display_name)
VALUES ('OPERATION', '운영')
ON CONFLICT (code) DO UPDATE SET display_name = EXCLUDED.display_name, is_active = TRUE;

UPDATE posts SET category_code = 'OPERATION' WHERE category_code = 'OTHER';
DELETE FROM post_categories WHERE code = 'OTHER';

ALTER TABLE posts
    ALTER COLUMN visibility_audience_set_id DROP NOT NULL,
    ADD COLUMN audience_kind VARCHAR(20),
    ADD COLUMN audience_group VARCHAR(30),
    ADD CONSTRAINT ck_posts_audience_kind CHECK (audience_kind IN ('GROUP', 'POSITIONS')),
    ADD CONSTRAINT ck_posts_audience_group CHECK (
        audience_group IS NULL OR audience_group IN ('ALL_USERS', 'PLAYER', 'COMPLETED_MEMBER', 'OB')
    );

UPDATE posts
SET audience_kind = 'GROUP', audience_group = 'ALL_USERS'
WHERE audience_kind IS NULL;

ALTER TABLE posts ALTER COLUMN audience_kind SET NOT NULL;

CREATE TABLE post_audience_positions (
    post_id BIGINT NOT NULL,
    position VARCHAR(20) NOT NULL,
    PRIMARY KEY (post_id, position),
    CONSTRAINT fk_post_audience_positions_post FOREIGN KEY (post_id) REFERENCES posts (id) ON DELETE CASCADE,
    CONSTRAINT ck_post_audience_positions_position CHECK (
        position IN ('PM', 'DESIGN', 'ANDROID', 'IOS', 'WEB', 'MOBILE', 'SERVER', 'AI_NATIVE')
    )
);

ALTER TABLE assignment_post_details
    ALTER COLUMN deadline_at DROP NOT NULL,
    ALTER COLUMN submission_audience_set_id DROP NOT NULL,
    ADD COLUMN deadline_date DATE,
    ADD COLUMN submission_link_text VARCHAR(200);

UPDATE assignment_post_details
SET deadline_date = (deadline_at AT TIME ZONE 'Asia/Seoul')::date,
    submission_link_text = '제출하기'
WHERE deadline_date IS NULL;

ALTER TABLE assignment_post_details
    ALTER COLUMN deadline_date SET NOT NULL,
    ALTER COLUMN submission_link_text SET NOT NULL,
    ADD CONSTRAINT ck_assignment_post_details_link_text_not_blank CHECK (BTRIM(submission_link_text) <> '');

CREATE TABLE post_recipients (
    post_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    name_at_publish VARCHAR(100) NOT NULL,
    generation_number_at_publish INTEGER,
    position_at_publish VARCHAR(20),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (post_id, user_id),
    CONSTRAINT fk_post_recipients_post FOREIGN KEY (post_id) REFERENCES posts (id) ON DELETE CASCADE,
    CONSTRAINT fk_post_recipients_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT ck_post_recipients_name_not_blank CHECK (BTRIM(name_at_publish) <> ''),
    CONSTRAINT ck_post_recipients_generation_positive CHECK (
        generation_number_at_publish IS NULL OR generation_number_at_publish > 0
    ),
    CONSTRAINT ck_post_recipients_position CHECK (
        position_at_publish IS NULL OR position_at_publish IN ('PM', 'DESIGN', 'ANDROID', 'IOS', 'WEB', 'MOBILE', 'SERVER', 'AI_NATIVE')
    )
);

ALTER TABLE post_acknowledgements
    ADD CONSTRAINT fk_post_acknowledgements_recipient
        FOREIGN KEY (post_id, user_id) REFERENCES post_recipients (post_id, user_id);

CREATE INDEX ix_post_recipients_post_user ON post_recipients (post_id, user_id);
CREATE INDEX ix_post_acknowledgements_post_read ON post_acknowledgements (post_id, acknowledged_at, user_id);

CREATE TABLE post_image_uploads (
    storage_key VARCHAR(1024) PRIMARY KEY,
    generation_id BIGINT NOT NULL,
    owner_user_id BIGINT NOT NULL,
    original_filename VARCHAR(255) NOT NULL,
    expected_content_type VARCHAR(50) NOT NULL,
    expected_size_bytes BIGINT NOT NULL,
    expected_checksum_sha256 VARCHAR(44) NOT NULL,
    verified_content_type VARCHAR(50),
    verified_size_bytes BIGINT,
    verified_checksum_sha256 VARCHAR(44),
    status VARCHAR(20) NOT NULL,
    upload_expires_at TIMESTAMPTZ NOT NULL,
    cleanup_after TIMESTAMPTZ,
    cleanup_claimed_at TIMESTAMPTZ,
    cleanup_attempt_count INTEGER NOT NULL DEFAULT 0,
    attached_post_id BIGINT,
    deleted_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_post_image_uploads_generation FOREIGN KEY (generation_id) REFERENCES generations (id),
    CONSTRAINT fk_post_image_uploads_owner FOREIGN KEY (owner_user_id) REFERENCES users (id),
    CONSTRAINT fk_post_image_uploads_post FOREIGN KEY (attached_post_id) REFERENCES posts (id),
    CONSTRAINT ck_post_image_uploads_filename_not_blank CHECK (BTRIM(original_filename) <> ''),
    CONSTRAINT ck_post_image_uploads_content_type CHECK (expected_content_type IN ('image/jpeg', 'image/png')),
    CONSTRAINT ck_post_image_uploads_size CHECK (expected_size_bytes > 0 AND expected_size_bytes <= 10485760),
    CONSTRAINT ck_post_image_uploads_checksum CHECK (expected_checksum_sha256 ~ '^[A-Za-z0-9+/]{43}=$'),
    CONSTRAINT ck_post_image_uploads_status CHECK (status IN ('PENDING', 'UPLOADED_VERIFIED', 'ATTACHED', 'REJECTED', 'EXPIRED', 'DETACHED', 'DELETED')),
    CONSTRAINT ck_post_image_uploads_attachment CHECK (
        (status = 'ATTACHED' AND attached_post_id IS NOT NULL AND cleanup_after IS NULL)
        OR (status <> 'ATTACHED' AND attached_post_id IS NULL)
    )
);

CREATE INDEX ix_post_image_uploads_cleanup
    ON post_image_uploads (cleanup_after, storage_key)
    WHERE status IN ('PENDING', 'REJECTED', 'EXPIRED', 'DETACHED') AND cleanup_after IS NOT NULL;

CREATE TABLE post_creation_requests (
    generation_id BIGINT NOT NULL,
    actor_user_id BIGINT NOT NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    request_fingerprint CHAR(64) NOT NULL,
    post_id BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (generation_id, actor_user_id, idempotency_key),
    CONSTRAINT fk_post_creation_requests_generation FOREIGN KEY (generation_id) REFERENCES generations (id),
    CONSTRAINT fk_post_creation_requests_actor FOREIGN KEY (actor_user_id) REFERENCES users (id),
    CONSTRAINT fk_post_creation_requests_post FOREIGN KEY (post_id) REFERENCES posts (id),
    CONSTRAINT ck_post_creation_requests_fingerprint CHECK (request_fingerprint ~ '^[0-9a-f]{64}$')
);

ALTER TABLE posts
    ADD CONSTRAINT ck_posts_audience_shape CHECK (
        (category_code = 'ASSIGNMENT' AND audience_kind = 'POSITIONS' AND audience_group IS NULL)
        OR (category_code IN ('SESSION', 'OPERATION') AND audience_kind = 'GROUP' AND audience_group IS NOT NULL)
    );
