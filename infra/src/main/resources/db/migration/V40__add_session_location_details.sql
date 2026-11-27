ALTER TABLE sessions
    ADD COLUMN location_road_address VARCHAR(255),
    ADD COLUMN location_latitude NUMERIC(10, 7),
    ADD COLUMN location_longitude NUMERIC(11, 7),
    ADD COLUMN location_detail_address VARCHAR(255);

ALTER TABLE sessions
    ADD CONSTRAINT ck_sessions_location_details CHECK (
        (
            session_type = 'TEAM'
            AND location_road_address IS NULL
            AND location_latitude IS NULL
            AND location_longitude IS NULL
            AND location_detail_address IS NULL
        )
        OR
        (
            session_type = 'REGULAR'
            AND (
                (
                    location_road_address IS NULL
                    AND location_latitude IS NULL
                    AND location_longitude IS NULL
                    AND location_detail_address IS NULL
                )
                OR
                (
                    location_road_address IS NOT NULL
                    AND BTRIM(location_road_address) <> ''
                    AND location_latitude IS NOT NULL
                    AND location_latitude BETWEEN -90 AND 90
                    AND location_longitude IS NOT NULL
                    AND location_longitude BETWEEN -180 AND 180
                    AND (location_detail_address IS NULL OR BTRIM(location_detail_address) <> '')
                )
            )
        )
    );
