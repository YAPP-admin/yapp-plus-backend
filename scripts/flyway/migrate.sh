#!/usr/bin/env bash

set -euo pipefail

: "${FLYWAY_JDBC_URL:?FLYWAY_JDBC_URL is required}"
: "${FLYWAY_USERNAME:?FLYWAY_USERNAME is required}"
: "${FLYWAY_PASSWORD:?FLYWAY_PASSWORD is required}"

exec ./gradlew --no-daemon :infra:flywayMigrate
