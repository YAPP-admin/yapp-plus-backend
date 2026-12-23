ALTER TABLE gathering_post_photo_uploads
    ALTER COLUMN post_id DROP NOT NULL,
    ADD COLUMN gathering_id BIGINT REFERENCES gatherings(id),
    ADD CONSTRAINT ck_gathering_post_photo_upload_target CHECK (
        post_id IS NOT NULL OR (gathering_id IS NOT NULL AND attached_at IS NULL)
    );
