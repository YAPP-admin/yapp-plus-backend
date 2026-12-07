ALTER TABLE memberships ADD CONSTRAINT uk_membership_settlement_identity UNIQUE (id, user_id);

ALTER TABLE afterparty_settlement_recipients
    ALTER COLUMN afterparty_recipient_id DROP NOT NULL,
    ADD CONSTRAINT fk_settlement_recipient_membership_identity
        FOREIGN KEY (membership_id, user_id) REFERENCES memberships (id, user_id);
