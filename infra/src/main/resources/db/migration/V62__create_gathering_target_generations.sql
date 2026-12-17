CREATE TABLE gathering_target_generations (
    gathering_id BIGINT NOT NULL REFERENCES gatherings(id) ON DELETE CASCADE,
    generation_id BIGINT NOT NULL REFERENCES generations(id),
    PRIMARY KEY (generation_id, gathering_id)
);

CREATE INDEX ix_gathering_target_generations_gathering_id
    ON gathering_target_generations (gathering_id);
