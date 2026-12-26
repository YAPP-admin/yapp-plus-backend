-- Keep legacy timestamps and week numbers intact until the new writers are deployed.
ALTER TABLE gatherings
    ADD COLUMN opening_generation_id BIGINT REFERENCES generations(id),
    ADD COLUMN activity_start_date DATE,
    ADD COLUMN activity_end_date DATE,
    ADD COLUMN open_chat_url TEXT,
    ADD CONSTRAINT ck_gathering_activity_dates CHECK (
        (activity_start_date IS NULL AND activity_end_date IS NULL)
        OR (activity_start_date IS NOT NULL AND activity_end_date IS NOT NULL
            AND activity_start_date <= activity_end_date)
    );

-- A target generation says who may join. Only the generation active at registration
-- identifies the opening generation. Unknown legacy rows stay visible across generations.
UPDATE gatherings g
SET opening_generation_id = (
        SELECT gen.id FROM generations gen
        WHERE (g.created_at AT TIME ZONE 'Asia/Seoul')::date
              BETWEEN gen.activity_started_at AND gen.activity_ended_at
    ),
    activity_start_date = (g.recruitment_closes_at AT TIME ZONE 'Asia/Seoul')::date,
    activity_end_date = date_trunc('week', g.recruitment_closes_at AT TIME ZONE 'Asia/Seoul')::date + 97;

CREATE INDEX ix_gatherings_opening_generation ON gatherings (opening_generation_id)
    WHERE deleted_at IS NULL;
