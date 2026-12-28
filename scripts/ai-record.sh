#!/usr/bin/env bash
# Starts the API on this host with the "record" profile: LIVE model calls, billed to the owner, saved as
# *.recorded.json fixtures (r3.md 3.5). Owner's machine only; never CI. The credential is checked, never printed.
#   docker compose up -d db web && docker compose stop api   # the host API takes the api container's port 8082
#   RECORD_CONFIRM=yes bash scripts/ai-record.sh
# Then open the web dev server (npm run dev in web/), do the R3 tour steps tagged @record, stop with Ctrl+C, review the
# new files and commit them. Authored fixtures stay: the CI tour uses them.
# Environment: JAVA_HOME, MIZAN_DB_URL, MIZAN_DB_USER, MIZAN_DB_PASSWORD (default: the compose dev database).
set -euo pipefail
cd "$(dirname "$0")/.." || exit 1

if [ -n "${CI:-}" ]; then
  echo "ai-record: refuses to run in CI" >&2
  exit 1
fi
if [ -z "${ANTHROPIC_API_KEY:-}" ] && ! { command -v ant >/dev/null && ant auth status >/dev/null 2>&1; }; then
  echo "ai-record: no credential (sign in with 'ant auth login', or export the key in your own shell)" >&2
  exit 1
fi
if [ "${RECORD_CONFIRM:-}" != yes ]; then
  echo "ai-record: this calls and bills the live model. Set RECORD_CONFIRM=yes to start." >&2
  exit 1
fi

if [ -z "${JAVA_HOME:-}" ] && [ -d "C:/Program Files/Java/jdk-25.0.4.1" ]; then
  export JAVA_HOME="C:/Program Files/Java/jdk-25.0.4.1"
fi
root=$(pwd -W 2>/dev/null || pwd)
APP_AI_RECORD_COMMIT=$(git rev-parse --short HEAD 2>/dev/null || echo unknown)
export APP_AI_RECORD_COMMIT
export APP_AI_RECORD_DIR="$root/backend/src/main/resources/ai-fixtures"
export SERVER_PORT="${SERVER_PORT:-8082}"
export MIZAN_DB_URL="${MIZAN_DB_URL:-jdbc:postgresql://127.0.0.1:5434/mizan}"
cd backend
exec ./mvnw spring-boot:run -Dspring-boot.run.profiles=mocks,record
