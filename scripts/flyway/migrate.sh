#!/usr/bin/env bash

set -euo pipefail

: "${DB_JDBC_URL:?DB_JDBC_URL is required}"
: "${DB_USERNAME:?DB_USERNAME is required}"
: "${DB_PASSWORD:?DB_PASSWORD is required}"

case "${FLYWAY_DEV_PERSONAL_CASCADE_ENABLED:-false}" in
    true)
        if [[ "${ENVIRONMENT:-}" != "dev" ]]; then
            echo "Dev personal cascade requires ENVIRONMENT=dev." >&2
            exit 1
        fi
        if [[ "${GITHUB_ACTIONS:-false}" == "true" && "${GITHUB_REF:-}" != "refs/heads/dev" ]]; then
            echo "Dev personal cascade requires the dev branch." >&2
            exit 1
        fi
        ;;
    false) ;;
    *)
        echo "FLYWAY_DEV_PERSONAL_CASCADE_ENABLED must be true or false." >&2
        exit 1
        ;;
esac

case "${DB_JDBC_URL}" in
    jdbc:postgresql://*:6543/*) ;;
    *)
        echo "DB_JDBC_URL must use the Supabase transaction pooler on port 6543." >&2
        exit 1
        ;;
esac

export FLYWAY_JDBC_URL="${DB_JDBC_URL/:6543/:5432}"
export FLYWAY_USERNAME="${DB_USERNAME}"
export FLYWAY_PASSWORD="${DB_PASSWORD}"

if [[ "${GITHUB_ACTIONS:-false}" == "true" ]]; then
    echo "::add-mask::${FLYWAY_JDBC_URL}"
fi

case "${FLYWAY_OPERATION:-MIGRATE}" in
    CHECK)
        exec ./gradlew --no-daemon --no-configuration-cache :infra:flywayCheck
        ;;
    MIGRATE)
        exec ./gradlew --no-daemon --no-configuration-cache :infra:flywayMigrate
        ;;
    *)
        echo "FLYWAY_OPERATION must be CHECK or MIGRATE." >&2
        exit 1
        ;;
esac
