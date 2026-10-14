CREATE TABLE registration_tokens (
    token_hash VARCHAR(64) PRIMARY KEY,
    oidc_provider VARCHAR(20) NOT NULL,
    oidc_subject VARCHAR(255) NOT NULL,
    oidc_email VARCHAR(320),
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_registration_tokens_provider CHECK (oidc_provider IN ('KAKAO', 'APPLE')),
    CONSTRAINT ck_registration_tokens_subject_not_blank CHECK (BTRIM(oidc_subject) <> '')
);

CREATE INDEX ix_registration_tokens_expiry ON registration_tokens (expires_at);

CREATE TABLE auth_sessions (
    session_id UUID PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users (id),
    access_token_hash VARCHAR(64) NOT NULL UNIQUE,
    refresh_token_hash VARCHAR(64) NOT NULL UNIQUE,
    access_expires_at TIMESTAMPTZ NOT NULL,
    refresh_expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX ix_auth_sessions_user ON auth_sessions (user_id);
CREATE INDEX ix_auth_sessions_refresh_expiry ON auth_sessions (refresh_expires_at);

CREATE TABLE oidc_authorization_attempts (
    state_hash VARCHAR(64) PRIMARY KEY,
    oidc_provider VARCHAR(20) NOT NULL,
    client_type VARCHAR(20) NOT NULL,
    expected_nonce VARCHAR(255) NOT NULL,
    pkce_verifier VARCHAR(255),
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_oidc_attempts_provider CHECK (oidc_provider IN ('KAKAO', 'APPLE')),
    CONSTRAINT ck_oidc_attempts_client CHECK (client_type IN ('WEB', 'ANDROID'))
);

CREATE INDEX ix_oidc_attempts_expiry ON oidc_authorization_attempts (expires_at);

CREATE TABLE oidc_mobile_handoffs (
    code_hash VARCHAR(64) PRIMARY KEY,
    oidc_provider VARCHAR(20) NOT NULL,
    oidc_subject VARCHAR(255) NOT NULL,
    oidc_email VARCHAR(320),
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_oidc_handoffs_provider CHECK (oidc_provider IN ('KAKAO', 'APPLE'))
);

CREATE INDEX ix_oidc_handoffs_expiry ON oidc_mobile_handoffs (expires_at);

CREATE TABLE oidc_credential_consumptions (
    credential_fingerprint VARCHAR(64) PRIMARY KEY,
    oidc_provider VARCHAR(20) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_oidc_consumptions_provider CHECK (oidc_provider IN ('KAKAO', 'APPLE'))
);
