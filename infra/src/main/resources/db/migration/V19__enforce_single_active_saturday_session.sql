DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM sessions
        WHERE deleted_at IS NULL
          AND EXTRACT(ISODOW FROM starts_at AT TIME ZONE 'Asia/Seoul') = 6
        GROUP BY generation_id, ((starts_at AT TIME ZONE 'Asia/Seoul')::date)
        HAVING COUNT(*) > 1
    ) THEN
        RAISE EXCEPTION USING
            ERRCODE = '23505',
            MESSAGE = 'Duplicate active Saturday sessions exist for a generation.';
    END IF;
END
$$;

CREATE UNIQUE INDEX uk_sessions_active_generation_saturday_date
    ON sessions (generation_id, ((starts_at AT TIME ZONE 'Asia/Seoul')::date))
    WHERE deleted_at IS NULL
      AND EXTRACT(ISODOW FROM starts_at AT TIME ZONE 'Asia/Seoul') = 6;
