"""Validate swapped development configuration before preparing a change set."""

import os
import re
import sys
from urllib.parse import urlsplit


DEV_WEB_ORIGIN = "https://yapp-plus-web-dev.yappplus-official.workers.dev"
DEV_CORS_ORIGINS = "https://yapp-plus-admin-dev.yappplus-official.workers.dev," + DEV_WEB_ORIGIN
DEV_APPLE_APP_ID = "org.yapp.yappplus.dev"
GOOGLE_CALLBACK_PATH = "/api/auth/oidc/google/callback"
GOOGLE_WEB_CLIENT_ID_PATTERN = re.compile(r"[A-Za-z0-9-]+\.apps\.googleusercontent\.com")
PROJECT_REF_PATTERN = re.compile(r"[a-z0-9]{20}")


def https_origin(name, value):
    try:
        parsed = urlsplit(value)
        host = parsed.hostname
    except ValueError:
        raise ValueError("INVALID_" + name) from None
    if (
        parsed.scheme != "https"
        or not host
        or not re.fullmatch(r"[a-z0-9]+(?:[.-][a-z0-9]+)*", host)
        or value != "https://" + host
    ):
        raise ValueError("INVALID_" + name)
    return value


def validate_database_target(env):
    candidate = env.get("DEV_DB_PROJECT_REF", "")
    live = env.get("LIVE_DB_PROJECT_REF", "")
    if not all(PROJECT_REF_PATTERN.fullmatch(value) for value in (candidate, live)) or candidate == live:
        raise ValueError("INVALID_DEV_DATABASE_PROJECT_REFS")

    username = env.get("DB_USERNAME", "")
    jdbc_url = env.get("DB_JDBC_URL", "")
    if not re.fullmatch(r"[a-z_][a-z_0-9]*\." + candidate, username) or not re.fullmatch(
        r"jdbc:postgresql://[a-z0-9-]+\.pooler\.supabase\.com:6543/postgres(?:\?[^\s#]*)?", jdbc_url
    ):
        raise ValueError("INVALID_DEV_DATABASE_TARGET")


def validate(env):
    if (
        env.get("AWS_REGION"),
        env.get("STACK_NAME"),
        env.get("PHYSICAL_ENVIRONMENT"),
        env.get("DEPLOYMENT_ENVIRONMENT"),
    ) != ("ap-northeast-2", "yappplus-prod", "prod", "dev"):
        raise ValueError("INVALID_SWITCHED_DEV_TARGET")
    if env.get("CORS_ALLOWED_ORIGINS") not in (DEV_CORS_ORIGINS, DEV_CORS_ORIGINS + ",http://localhost:3000,http://localhost:3001,http://localhost:3002,http://localhost:3003,http://localhost:3004"):
        raise ValueError("INVALID_SWITCHED_DEV_CORS")
    if env.get("WEB_APP_ORIGIN") != DEV_WEB_ORIGIN:
        raise ValueError("INVALID_SWITCHED_DEV_WEB_ORIGIN")
    if env.get("APPLE_IOS_CLIENT_ID") != DEV_APPLE_APP_ID:
        raise ValueError("INVALID_SWITCHED_DEV_APPLE_APP_ID")
    if env.get("NOTIFICATION_DEV_ALLOW_ALL_RECIPIENTS", "false") not in ("true", "false"):
        raise ValueError("INVALID_SWITCHED_DEV_NOTIFICATION_RECIPIENTS")

    dev_client_id = env.get("DEV_GOOGLE_WEB_CLIENT_ID", "")
    live_client_id = env.get("LIVE_GOOGLE_WEB_CLIENT_ID", "")
    if not all(GOOGLE_WEB_CLIENT_ID_PATTERN.fullmatch(item) for item in (dev_client_id, live_client_id)):
        raise ValueError("INVALID_GOOGLE_WEB_CLIENT_ID")
    if not env.get("DEV_GOOGLE_WEB_CLIENT_SECRET", "").strip():
        raise ValueError("MISSING_DEV_GOOGLE_WEB_CLIENT_SECRET")

    dev_origin = https_origin("DEV_API_ORIGIN", env.get("DEV_API_ORIGIN", ""))
    live_origin = https_origin("LIVE_API_ORIGIN", env.get("LIVE_API_ORIGIN", ""))
    if dev_origin == live_origin:
        raise ValueError("SHARED_DEV_AND_LIVE_API_ORIGIN")
    if env.get("GOOGLE_REDIRECT_URI") != dev_origin + GOOGLE_CALLBACK_PATH:
        raise ValueError("INVALID_SWITCHED_DEV_GOOGLE_CALLBACK")
    validate_database_target(env)


def main():
    try:
        if sys.argv[1:] == ["--database-only"]:
            validate_database_target(os.environ)
        elif not sys.argv[1:]:
            validate(os.environ)
        else:
            raise ValueError("INVALID_ARGUMENTS")
    except ValueError as error:
        print(f"Switched development configuration rejected ({error})", file=sys.stderr)
        return 1
    print("Switched development inputs accepted. Verify actual AWS target, DB isolation and OAuth registration separately.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
