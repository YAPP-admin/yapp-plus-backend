#!/usr/bin/env bash

set -euo pipefail

: "${DB_JDBC_URL:?DB_JDBC_URL is required}"
: "${DB_USERNAME:?DB_USERNAME is required}"
: "${DB_PASSWORD:?DB_PASSWORD is required}"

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
        exec ./gradlew --no-daemon :infra:flywayCheck
        ;;
    MIGRATE)
        exec ./gradlew --no-daemon :infra:flywayMigrate
        ;;
    *)
        echo "FLYWAY_OPERATION must be CHECK or MIGRATE." >&2
        exit 1
        ;;
esac
