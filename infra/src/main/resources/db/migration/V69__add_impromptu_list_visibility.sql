ALTER TABLE impromptu
    ADD COLUMN deleted_at TIMESTAMPTZ CHECK (deleted_at >= created_at),
    ADD COLUMN host_ineligible_at TIMESTAMPTZ CHECK (host_ineligible_at >= created_at),
    ADD COLUMN admin_hidden_at TIMESTAMPTZ CHECK (admin_hidden_at >= created_at),
    ADD COLUMN admin_hidden_reason TEXT,
    ADD COLUMN manually_closed_at TIMESTAMPTZ
        CHECK (manually_closed_at >= created_at AND manually_closed_at < recruitment_deadline_at),
    ADD COLUMN closed_by_staff_id BIGINT REFERENCES staff(id) CHECK (closed_by_staff_id IS NULL OR manually_closed_at IS NOT NULL),
    ADD CHECK (
        (admin_hidden_at IS NULL AND admin_hidden_reason IS NULL) OR
        (admin_hidden_at IS NOT NULL AND admin_hidden_reason IS NOT NULL
            AND admin_hidden_reason ~ '[^[:space:]]')
    );

CREATE INDEX impromptu_visible_created_id_idx ON impromptu (created_at DESC, id DESC)
    WHERE deleted_at IS NULL AND host_ineligible_at IS NULL AND admin_hidden_at IS NULL;
