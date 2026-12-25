ALTER TABLE gatherings
    ALTER COLUMN capacity DROP NOT NULL,
    ALTER COLUMN subtitle DROP NOT NULL,
    DROP CONSTRAINT gatherings_check,
    ADD CONSTRAINT ck_gathering_activity_start CHECK (
        capacity IS NULL OR created_at < recruitment_closes_at
    ),
    ADD CONSTRAINT ck_gathering_explicit_period CHECK (
        capacity IS NOT NULL OR (opening_generation_id IS NOT NULL AND activity_start_date IS NOT NULL
            AND activity_end_date IS NOT NULL
            AND recruitment_closes_at = (activity_start_date::timestamp AT TIME ZONE 'Asia/Seoul'))
    );

ALTER TABLE gathering_activity_posts
    DROP CONSTRAINT gathering_activity_posts_activity_week_check,
    ALTER COLUMN activity_week TYPE INTEGER,
    ADD CONSTRAINT ck_gathering_activity_week_positive CHECK (activity_week > 0);
