CREATE TABLE impromptu_record_photo_uploads (
    LIKE impromptu_thumbnail_uploads INCLUDING CONSTRAINTS,
    PRIMARY KEY (reference),
    FOREIGN KEY (owner_user_id) REFERENCES users (id),
    record_impromptu_id BIGINT NOT NULL REFERENCES impromptu (id)
);

CREATE TABLE impromptu_records (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    impromptu_id BIGINT NOT NULL,
    author_user_id BIGINT NOT NULL,
    body TEXT CHECK (char_length(body) <= 500),
    photo_references TEXT[] NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (impromptu_id, author_user_id) REFERENCES impromptu_participants (impromptu_id, user_id),
    CHECK (array_ndims(photo_references) = 1 AND cardinality(photo_references) BETWEEN 1 AND 10),
    CHECK (CASE WHEN array_ndims(photo_references) = 1 THEN array_position(photo_references, NULL) IS NULL ELSE FALSE END)
);

CREATE INDEX impromptu_records_recent_idx ON impromptu_records (impromptu_id, created_at DESC, id DESC);
