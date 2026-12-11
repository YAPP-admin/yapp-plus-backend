CREATE TABLE app_version_policies (
    platform TEXT PRIMARY KEY CHECK (platform IN ('android', 'ios')),
    minimum_build_version BIGINT NOT NULL CHECK (minimum_build_version >= 0)
);

INSERT INTO app_version_policies (platform, minimum_build_version)
VALUES ('android', 0), ('ios', 0);
