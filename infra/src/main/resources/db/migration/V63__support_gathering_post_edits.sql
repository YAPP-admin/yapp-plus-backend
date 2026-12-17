ALTER TABLE gathering_activity_posts ALTER COLUMN body TYPE TEXT;

CREATE TABLE gathering_post_photo_uploads (
    reference TEXT PRIMARY KEY,
    post_id BIGINT NOT NULL REFERENCES gathering_activity_posts(id),
    uploader_user_id BIGINT NOT NULL REFERENCES users(id),
    content_type TEXT NOT NULL CHECK (content_type IN ('image/jpeg', 'image/png')),
    size_bytes BIGINT NOT NULL CHECK (size_bytes BETWEEN 1 AND 10485760),
    checksum_sha256 VARCHAR(44) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    attached_at TIMESTAMPTZ
);

CREATE INDEX ix_gathering_post_photo_uploads_post ON gathering_post_photo_uploads (post_id);
