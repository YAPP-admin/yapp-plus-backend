#!/usr/bin/env python3
"""Validate environment-scoped notification references in an environment deployment job."""

import os
import re
import sys


class ValidationError(Exception):
    """A fixed, non-sensitive configuration error."""


def validate(env):
    ref = env.get("GITHUB_REF")
    stack = env.get("STACK_NAME")
    if (ref, stack) == ("refs/heads/dev", "yappplus-dev"):
        environment = "dev"
    elif (ref, stack) == ("refs/heads/main", "yappplus-prod"):
        environment = "prod"
    else:
        raise ValidationError("INVALID_DEPLOY_CONTEXT")

    enabled = env.get("ENABLE_NOTIFICATION_SEND", "false")
    allow_all = env.get("NOTIFICATION_DEV_ALLOW_ALL_RECIPIENTS", "false")
    if enabled not in ("true", "false") or allow_all not in ("true", "false"):
        raise ValidationError("INVALID_NOTIFICATION_FLAG")
    if environment == "prod" and allow_all == "true":
        raise ValidationError("PROD_DEV_RECIPIENT_MODE_FORBIDDEN")

    region = env.get("AWS_REGION", "")
    role = env.get("AWS_DEPLOY_ROLE_ARN", "")
    match = re.fullmatch(r"arn:(aws|aws-us-gov|aws-cn):iam::([0-9]{12}):role/yappplus-" + environment + r"-deploy", role)
    if not match or not re.fullmatch(r"[a-z]{2}(?:-gov)?-[a-z]+-\d", region):
        raise ValidationError("INVALID_DEPLOY_TARGET")
    partition, account = match.groups()

    expected_project = env.get("NOTIFICATION_EXPECTED_FIREBASE_PROJECT_ID", "")
    if expected_project and not re.fullmatch(r"[a-z][a-z0-9-]{4,61}[a-z0-9]", expected_project):
        raise ValidationError("INVALID_FIREBASE_PROJECT_ID")

    purposes = {
        "NOTIFICATION_HMAC_SECRET_ARN": r"hmac(?:-[A-Za-z0-9/_+=.@-]+)?",
        "NOTIFICATION_PREVIOUS_HMAC_SECRET_ARN": r"(?:hmac|previous-hmac)(?:-[A-Za-z0-9/_+=.@-]+)?",
        "NOTIFICATION_FIREBASE_SECRET_ARN": r"firebase",
        "NOTIFICATION_DEV_ALLOWLIST_SECRET_ARN": r"allowlist(?:-[A-Za-z0-9/_+=.@-]+)?",
    }
    for variable, purpose in purposes.items():
        value = env.get(variable, "")
        if not value:
            continue
        pattern = (rf"arn:{partition}:secretsmanager:{region}:{account}:secret:"
                   rf"yappplus-{environment}-notification-{purpose}-[A-Za-z0-9]{{6}}")
        if not re.fullmatch(pattern, value):
            raise ValidationError("INVALID_NOTIFICATION_SECRET_TARGET")

    kms = env.get("NOTIFICATION_KMS_KEY_ARN", "")
    if kms and not re.fullmatch(rf"arn:{partition}:kms:{region}:{account}:key/[A-Za-z0-9-]+", kms):
        raise ValidationError("INVALID_NOTIFICATION_KMS_TARGET")
    if environment == "prod" and env.get("NOTIFICATION_DEV_ALLOWLIST_SECRET_ARN"):
        raise ValidationError("PROD_DEV_ALLOWLIST_FORBIDDEN")
    if enabled == "true":
        if region != "ap-northeast-2":
            raise ValidationError("UNSUPPORTED_NOTIFICATION_REGION")
        if not all(env.get(name) for name in (
            "NOTIFICATION_KMS_KEY_ARN", "NOTIFICATION_HMAC_SECRET_ARN",
            "NOTIFICATION_FIREBASE_SECRET_ARN", "NOTIFICATION_EXPECTED_FIREBASE_PROJECT_ID",
        )):
            raise ValidationError("MISSING_NOTIFICATION_CONFIGURATION")
        if environment == "prod":
            if expected_project != "yappplus-prod":
                raise ValidationError("INVALID_PRODUCTION_FIREBASE_PROJECT")
            return
        allowlist = env.get("NOTIFICATION_DEV_ALLOWLIST_SECRET_ARN", "")
        if (allow_all == "true" and allowlist) or (allow_all == "false" and not allowlist):
            raise ValidationError("INVALID_DEV_RECIPIENT_GATE")


def main():
    try:
        validate(os.environ)
    except ValidationError as exc:
        print(f"Notification deployment configuration rejected ({exc})", file=sys.stderr)
        return 1
    print("Notification deployment configuration accepted")
    return 0


if __name__ == "__main__":
    sys.exit(main())
