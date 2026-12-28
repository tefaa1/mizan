#!/bin/sh
# Starts the API in two steps, so the long-running server never holds the migration owner's credentials:
#   1. a short-lived JVM applies the Flyway migrations as the owner (MIZAN_FLYWAY_USER / MIZAN_FLYWAY_PASSWORD) and exits;
#   2. the server starts with Flyway disabled, without those variables, and with the owner settings blanked (they
#      would otherwise fall back to the local demo defaults of application.yaml): it connects as mizan_app only.
# Set MIZAN_MIGRATE_ON_START=false to skip step 1 (when migrations run elsewhere, e.g. a release job).
set -eu

LAUNCHER=org.springframework.boot.loader.launch.JarLauncher

if [ "${MIZAN_MIGRATE_ON_START:-true}" = "true" ]; then
  java "$LAUNCHER" --mizan.migrate-only
fi

exec env -u MIZAN_FLYWAY_USER -u MIZAN_FLYWAY_PASSWORD \
  SPRING_FLYWAY_ENABLED=false SPRING_FLYWAY_USER= SPRING_FLYWAY_PASSWORD= \
  java "$LAUNCHER" "$@"
