ALTER TABLE users DROP CONSTRAINT ck_users_oidc_provider;
ALTER TABLE users ADD CONSTRAINT ck_users_oidc_provider CHECK (oidc_provider IN ('KAKAO', 'APPLE', 'GOOGLE'));

ALTER TABLE registration_tokens DROP CONSTRAINT ck_registration_tokens_provider;
ALTER TABLE registration_tokens ADD CONSTRAINT ck_registration_tokens_provider CHECK (oidc_provider IN ('KAKAO', 'APPLE', 'GOOGLE'));

ALTER TABLE oidc_authorization_attempts DROP CONSTRAINT ck_oidc_attempts_provider;
ALTER TABLE oidc_authorization_attempts ADD CONSTRAINT ck_oidc_attempts_provider CHECK (oidc_provider IN ('KAKAO', 'APPLE', 'GOOGLE'));

ALTER TABLE oidc_mobile_handoffs DROP CONSTRAINT ck_oidc_handoffs_provider;
ALTER TABLE oidc_mobile_handoffs ADD CONSTRAINT ck_oidc_handoffs_provider CHECK (oidc_provider IN ('KAKAO', 'APPLE', 'GOOGLE'));

ALTER TABLE oidc_credential_consumptions DROP CONSTRAINT ck_oidc_consumptions_provider;
ALTER TABLE oidc_credential_consumptions ADD CONSTRAINT ck_oidc_consumptions_provider CHECK (oidc_provider IN ('KAKAO', 'APPLE', 'GOOGLE'));
