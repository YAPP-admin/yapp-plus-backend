ALTER TABLE gathering_activity_post_comments
    ADD COLUMN edited_at TIMESTAMPTZ CHECK (edited_at >= created_at);
