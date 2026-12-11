"""Fail before production migrations when deployment configuration is incomplete.

Only fixed error codes or configuration key names may be logged; never values.
This validates configuration syntax, not AWS resource existence or DB readiness.
"""
import os
import re
import sys
from urllib.parse import urlsplit

from validate_notification_deploy import ValidationError, validate as validate_notifications


REQUIRED = (
    "AWS_REGION", "STACK_NAME", "ARTIFACT_BUCKET", "AWS_DEPLOY_ROLE_ARN",
    "AWS_CLOUDFORMATION_EXECUTION_ROLE_ARN", "LAMBDA_PERMISSIONS_BOUNDARY_ARN",
    "DB_JDBC_URL", "DB_USERNAME", "DB_PASSWORD", "GOOGLE_WEB_CLIENT_ID",
    "GOOGLE_WEB_CLIENT_SECRET", "GOOGLE_REDIRECT_URI", "WEB_APP_ORIGIN",
    "NOTIFICATION_KMS_KEY_ARN",
)
FLAGS = (
    "ENABLE_API_SNAPSTART", "ENABLE_APPLE_LOGIN", "ENABLE_APPLE_BROWSER_LOGIN",
    "ENABLE_APPLE_NOTIFICATIONS", "ENABLE_APPLE_REVOKE_WORKER",
)
PROD_ORIGINS = "https://yapp-plus-web.vercel.app,https://yapp-plus-admin.vercel.app"
PROD_ORIGINS_WITH_LOCALHOST = ",".join(
    [*(f"http://localhost:{port}" for port in range(3000, 3005)), PROD_ORIGINS]
)


def validate_cors(origins):
    if origins not in (PROD_ORIGINS, PROD_ORIGINS_WITH_LOCALHOST):
        raise ValidationError("INVALID_PRODUCTION_CORS")


def validate(env):
    if (env.get("GITHUB_REF"), env.get("STACK_NAME")) != ("refs/heads/main", "yappplus-prod"):
        raise ValidationError("INVALID_PRODUCTION_CONTEXT")
    for name in REQUIRED:
        if not env.get(name, "").strip():
            raise ValidationError("MISSING_" + name)
    if env.get("AWS_REGION") != "ap-northeast-2" or env.get("ENABLE_PUBLIC_API") != "true":
        raise ValidationError("INVALID_PRODUCTION_TARGET")
    role = re.fullmatch(r"arn:aws:iam::([0-9]{12}):role/yappplus-prod-deploy", env["AWS_DEPLOY_ROLE_ARN"])
    if not role:
        raise ValidationError("INVALID_PRODUCTION_ROLE")
    account = role.group(1)
    if env["AWS_CLOUDFORMATION_EXECUTION_ROLE_ARN"] != f"arn:aws:iam::{account}:role/yappplus-prod-cloudformation-execution":
        raise ValidationError("INVALID_PRODUCTION_EXECUTION_ROLE")
    allowed_boundaries = {f"arn:aws:iam::{account}:policy/yappplus-lambda-boundary",
                          f"arn:aws:iam::{account}:policy/yappplus-prod-activation-lambda-boundary"}
    if env["LAMBDA_PERMISSIONS_BOUNDARY_ARN"] not in allowed_boundaries:
        raise ValidationError("INVALID_PRODUCTION_BOUNDARY")
    for flag in FLAGS:
        if env.get(flag, "false") not in ("true", "false"):
            raise ValidationError("INVALID_" + flag)
    try:
        origin = urlsplit(env["WEB_APP_ORIGIN"])
        callback = urlsplit(env["GOOGLE_REDIRECT_URI"])
        if (origin.scheme != "https" or not origin.hostname or origin.username or origin.password
                or origin.path not in ("", "/") or origin.query or origin.fragment):
            raise ValidationError("INVALID_PRODUCTION_WEB_ORIGIN")
        if (callback.scheme != "https" or not callback.hostname or callback.username or callback.password
                or callback.path != "/api/auth/oidc/google/callback" or callback.query or callback.fragment):
            raise ValidationError("INVALID_PRODUCTION_GOOGLE_CALLBACK")
    except ValueError:
        raise ValidationError("INVALID_PRODUCTION_WEB_URL") from None
    validate_cors(env.get("CONFIGURED_CORS_ALLOWED_ORIGINS"))
    if env.get("APPLE_REDIRECT_URI") and not re.fullmatch(r"https://[A-Za-z0-9.-]+/[^?#]+", env["APPLE_REDIRECT_URI"]):
        raise ValidationError("INVALID_APPLE_REDIRECT_URI")
    if env.get("ENABLE_APPLE_LOGIN") == "true":
        if any(env.get(flag) != "true" for flag in ("ENABLE_APPLE_NOTIFICATIONS", "ENABLE_APPLE_REVOKE_WORKER")):
            raise ValidationError("MISSING_APPLE_LIFECYCLE_CONFIGURATION")
    if env.get("ENABLE_APPLE_BROWSER_LOGIN") == "true":
        if env.get("ENABLE_APPLE_LOGIN") != "true" or not all(env.get(key) for key in ("APPLE_SERVICE_ID", "APPLE_REDIRECT_URI")):
            raise ValidationError("MISSING_APPLE_BROWSER_CONFIGURATION")
    if env.get("ENABLE_APPLE_NOTIFICATIONS") == "true" and env.get("ENABLE_APPLE_REVOKE_WORKER") != "true":
        raise ValidationError("MISSING_APPLE_REVOKE_WORKER")
    if env.get("ENABLE_APPLE_REVOKE_WORKER") == "true":
        if env.get("APPLE_SIGNING_SOURCE_CONFIGURED") != "true":
            raise ValidationError("MISSING_APPLE_SIGNING_SOURCE")
        for key in ("APPLE_IOS_CLIENT_ID", "APPLE_TEAM_ID", "APPLE_KEY_ID",
                    "APPLE_PRIVATE_KEY_SECRET_ARN", "APPLE_CREDENTIAL_KMS_KEY_ARN"):
            if not env.get(key, "").strip():
                raise ValidationError("MISSING_" + key)
        if not re.fullmatch(rf"arn:aws:secretsmanager:ap-northeast-2:{account}:secret:yappplus-prod-apple-private-key-[A-Za-z0-9]{{6}}", env["APPLE_PRIVATE_KEY_SECRET_ARN"]):
            raise ValidationError("INVALID_PRODUCTION_APPLE_SECRET")
        if not re.fullmatch(rf"arn:aws:kms:ap-northeast-2:{account}:key/[A-Za-z0-9-]+", env["APPLE_CREDENTIAL_KMS_KEY_ARN"]):
            raise ValidationError("INVALID_PRODUCTION_APPLE_KMS")
    if any(env.get(flag) == "true" for flag in ("ENABLE_APPLE_LOGIN", "ENABLE_APPLE_NOTIFICATIONS",
                                                 "ENABLE_APPLE_REVOKE_WORKER", "ENABLE_NOTIFICATION_SEND")):
        if env["LAMBDA_PERMISSIONS_BOUNDARY_ARN"] != f"arn:aws:iam::{account}:policy/yappplus-prod-activation-lambda-boundary":
            raise ValidationError("PRODUCTION_ACTIVATION_BOUNDARY_REQUIRED")
    if env.get("ENABLE_NOTIFICATION_SEND") == "true" and env.get("NOTIFICATION_FIREBASE_SOURCE_CONFIGURED") != "true":
        raise ValidationError("MISSING_FIREBASE_SOURCE")
    # Sending is opt-in and must retain production recipient/project isolation.
    validate_notifications(env)


def main():
    try:
        validate(os.environ)
    except ValidationError as error:
        print(f"Production configuration rejected ({error})", file=sys.stderr)
        return 1
    print("Production configuration accepted; DB and AWS resource readiness still require verification.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
