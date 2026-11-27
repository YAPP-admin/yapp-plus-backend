CREATE TABLE apple_identity_states (
    primary_app_id VARCHAR(255) NOT NULL,
    oidc_subject VARCHAR(255) NOT NULL,
    user_id BIGINT REFERENCES users(id) ON DELETE SET NULL,
    generation_started_at TIMESTAMPTZ,
    unbound_at TIMESTAMPTZ,
    status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE',
    last_event_at TIMESTAMPTZ,
    last_auth_at TIMESTAMPTZ,
    last_revoke_completed_at TIMESTAMPTZ,
    reactivation_not_before TIMESTAMPTZ,
    email_forwarding_enabled BOOLEAN,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (primary_app_id, oidc_subject),
    CONSTRAINT ck_apple_identity_state_status CHECK (status IN ('ACTIVE', 'REVOKED', 'PERMANENTLY_BLOCKED')),
    CONSTRAINT ck_apple_identity_generation CHECK ((user_id IS NULL) = (generation_started_at IS NULL))
);

CREATE INDEX ix_apple_identity_user ON apple_identity_states(user_id) WHERE user_id IS NOT NULL;

CREATE TABLE apple_notification_receipts (
    jti VARCHAR(255) PRIMARY KEY,
    primary_app_id VARCHAR(255) NOT NULL,
    oidc_subject VARCHAR(255),
    event_type VARCHAR(64) NOT NULL,
    event_time TIMESTAMPTZ NOT NULL,
    outcome VARCHAR(32) NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_apple_notification_outcome CHECK (outcome IN ('APPLIED', 'STALE', 'UNKNOWN_SUBJECT', 'UNSUPPORTED'))
);

CREATE INDEX ix_apple_notification_subject_time ON apple_notification_receipts(primary_app_id, oidc_subject, event_time DESC);

CREATE TABLE apple_credentials (
    attempt_id UUID PRIMARY KEY,
    primary_app_id VARCHAR(255) NOT NULL,
    oidc_subject VARCHAR(255) NOT NULL,
    client_id VARCHAR(255) NOT NULL,
    user_id BIGINT REFERENCES users(id) ON DELETE SET NULL,
    verified_auth_at TIMESTAMPTZ NOT NULL,
    encrypted_refresh_token BYTEA NOT NULL,
    expires_at TIMESTAMPTZ,
    state VARCHAR(20) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_apple_credential_state CHECK (state IN ('PENDING', 'ACTIVE', 'REVOKE_QUEUED', 'DISCARDED')),
    CONSTRAINT ck_apple_credential_pending CHECK ((state = 'PENDING' AND user_id IS NULL AND expires_at IS NOT NULL) OR state <> 'PENDING')
);

CREATE INDEX ix_apple_credential_pending_expiry ON apple_credentials(expires_at) WHERE state = 'PENDING';
CREATE INDEX ix_apple_credential_user ON apple_credentials(user_id) WHERE user_id IS NOT NULL;

ALTER TABLE registration_tokens ADD COLUMN apple_attempt_id UUID;
ALTER TABLE registration_tokens ADD COLUMN verified_token_issued_at TIMESTAMPTZ;
ALTER TABLE oidc_mobile_handoffs ADD COLUMN apple_attempt_id UUID;
ALTER TABLE oidc_mobile_handoffs ADD COLUMN verified_token_issued_at TIMESTAMPTZ;

CREATE TABLE apple_revoke_outbox (
    id UUID PRIMARY KEY,
    credential_id UUID NOT NULL UNIQUE,
    primary_app_id VARCHAR(255) NOT NULL,
    client_id VARCHAR(255) NOT NULL,
    oidc_subject VARCHAR(255),
    encrypted_refresh_token BYTEA,
    state VARCHAR(20) NOT NULL DEFAULT 'READY',
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    lease_owner VARCHAR(128),
    lease_until TIMESTAMPTZ,
    last_error_code VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMPTZ,
    CONSTRAINT ck_apple_revoke_state CHECK (state IN ('READY', 'LEASED', 'RETRY', 'SUCCEEDED', 'TERMINAL')),
    CONSTRAINT ck_apple_revoke_attempts CHECK (attempts >= 0),
    CONSTRAINT ck_apple_revoke_lease CHECK ((state = 'LEASED') = (lease_owner IS NOT NULL AND lease_until IS NOT NULL)),
    CONSTRAINT ck_apple_revoke_done CHECK (state <> 'SUCCEEDED' OR (encrypted_refresh_token IS NULL AND completed_at IS NOT NULL)),
    CONSTRAINT ck_apple_revoke_live_subject CHECK ((state NOT IN ('READY', 'RETRY', 'LEASED') AND encrypted_refresh_token IS NULL) OR oidc_subject IS NOT NULL)
);

CREATE INDEX ix_apple_revoke_due ON apple_revoke_outbox(next_attempt_at) WHERE state IN ('READY', 'RETRY', 'LEASED');
