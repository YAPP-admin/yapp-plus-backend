CREATE TABLE impromptu_thumbnail_uploads (
    reference TEXT PRIMARY KEY,
    owner_user_id BIGINT NOT NULL REFERENCES users (id),
    content_type TEXT NOT NULL CHECK (content_type IN ('image/jpeg', 'image/png')),
    size_bytes BIGINT NOT NULL CHECK (size_bytes BETWEEN 1 AND 10485760),
    checksum_sha256 VARCHAR(44) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE impromptu (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    host_user_id BIGINT NOT NULL REFERENCES users (id),
    title VARCHAR(30) NOT NULL CHECK (title ~ '[^[:space:]]'),
    body VARCHAR(300) NOT NULL CHECK (body ~ '[^[:space:]]'),
    thumbnail_reference TEXT NOT NULL UNIQUE CHECK (btrim(thumbnail_reference) <> ''),
    capacity INTEGER NOT NULL CHECK (capacity BETWEEN 2 AND 20),
    starts_date DATE NOT NULL,
    starts_time TIME WITHOUT TIME ZONE,
    recruitment_deadline_at TIMESTAMPTZ NOT NULL,
    open_chat_url TEXT,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL CHECK (updated_at >= created_at),
    CHECK (recruitment_deadline_at > created_at),
    CHECK (
        (starts_time IS NOT NULL AND recruitment_deadline_at <=
            ((starts_date + starts_time) AT TIME ZONE 'Asia/Seoul'))
        OR (starts_time IS NULL AND recruitment_deadline_at <
            ((starts_date + 1)::timestamp AT TIME ZONE 'Asia/Seoul'))
    )
);

CREATE INDEX impromptu_host_user_id_idx ON impromptu (host_user_id);

CREATE TABLE impromptu_participants (
    impromptu_id BIGINT NOT NULL REFERENCES impromptu (id),
    user_id BIGINT NOT NULL REFERENCES users (id),
    joined_at TIMESTAMPTZ NOT NULL,
    cancelled_at TIMESTAMPTZ CHECK (cancelled_at >= joined_at),
    PRIMARY KEY (impromptu_id, user_id)
);
