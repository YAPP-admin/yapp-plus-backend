DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM generations first_generation
        JOIN generations second_generation
          ON first_generation.id < second_generation.id
         AND daterange(
                first_generation.activity_started_at,
                first_generation.activity_ended_at,
                '[]'
             ) && daterange(
                second_generation.activity_started_at,
                second_generation.activity_ended_at,
                '[]'
             )
    ) THEN
        RAISE EXCEPTION 'Overlapping generation activity periods exist.';
    END IF;

    IF EXISTS (
        SELECT 1
        FROM sessions
        WHERE session_type NOT IN ('OFFLINE', 'REGULAR', 'TEAM')
    ) THEN
        RAISE EXCEPTION 'Unconvertible session types exist.';
    END IF;

    IF EXISTS (
        SELECT 1
        FROM sessions
        WHERE session_type IN ('OFFLINE', 'REGULAR')
          AND (
              location_name IS NULL
              OR BTRIM(location_name) = ''
              OR (location_url IS NOT NULL AND BTRIM(location_url) = '')
          )
    ) THEN
        RAISE EXCEPTION 'Regular session location data cannot satisfy the new constraint.';
    END IF;
END
$$;

ALTER TABLE sessions
    DROP CONSTRAINT ck_sessions_type,
    DROP CONSTRAINT ck_sessions_location_name_not_blank;

UPDATE sessions
SET session_type = 'REGULAR'
WHERE session_type = 'OFFLINE';

ALTER TABLE sessions
    ALTER COLUMN location_name DROP NOT NULL;

UPDATE sessions
SET location_name = NULL,
    location_url = NULL
WHERE session_type = 'TEAM';

ALTER TABLE sessions
    ADD CONSTRAINT ck_sessions_type CHECK (session_type IN ('REGULAR', 'TEAM')),
    ADD CONSTRAINT ck_sessions_location_by_type CHECK (
        (
            session_type = 'REGULAR'
            AND location_name IS NOT NULL
            AND BTRIM(location_name) <> ''
            AND (location_url IS NULL OR BTRIM(location_url) <> '')
        )
        OR
        (
            session_type = 'TEAM'
            AND location_name IS NULL
            AND location_url IS NULL
        )
    );

ALTER TABLE generations
    ADD CONSTRAINT ex_generations_activity_period_overlap
    EXCLUDE USING gist (
        daterange(activity_started_at, activity_ended_at, '[]') WITH &&
    );
