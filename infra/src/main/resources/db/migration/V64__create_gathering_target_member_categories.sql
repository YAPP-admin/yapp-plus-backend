CREATE TABLE gathering_target_member_categories (
    gathering_id BIGINT NOT NULL REFERENCES gatherings(id) ON DELETE CASCADE,
    member_category VARCHAR(20) NOT NULL
        CHECK (member_category IN ('PLAYER', 'ACTIVE_STAFF', 'FORMER_STAFF', 'OB', 'COMPLETED_MEMBER')),
    PRIMARY KEY (gathering_id, member_category)
);
