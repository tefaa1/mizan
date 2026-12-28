#!/usr/bin/env bash
# Nightly backup (PRODUCT 8.10): pg_dump of the mizan database in custom format plus the role definitions, written to a
# folder on the machine that runs this script, with rotation. Runs against the running compose project "mizan" (with
# DOCKER_CONTEXT set, the same project on a remote Docker host, so the copy lands off that host); it starts and stops
# no container. Schedule, retention and restore steps: docs/runbook.md.
#   bash scripts/backup.sh                             # into ~/mizan-backups
#   MIZAN_BACKUP_DIR=/var/backups/mizan MIZAN_BACKUP_KEEP_DAYS=30 bash scripts/backup.sh
#   MIZAN_DB_CONTAINER=<name> bash scripts/backup.sh   # a Postgres container outside the compose project
# Writes mizan-<UTC time>.dump (pg_dump --format=custom as mizan_owner) and mizan-<UTC time>.roles.sql
# (pg_dumpall --roles-only --no-role-passwords: the roles a restore into a new cluster needs first), then deletes
# backups older than MIZAN_BACKUP_KEEP_DAYS (default 14: an assumption, not a policy). A failed run deletes nothing and
# leaves no partial file behind.
set -euo pipefail
cd "$(dirname "$0")/.." || exit 1

PROJECT=mizan
DB=mizan
OWNER=mizan_owner
# Default outside the working tree: a dump holds every tenant's data and must never end up in a commit.
dir="${MIZAN_BACKUP_DIR:-${HOME:-.}/mizan-backups}"
keep_days="${MIZAN_BACKUP_KEEP_DAYS:-14}"
case "$keep_days" in
  '' | *[!0-9]*)
    echo "backup: MIZAN_BACKUP_KEEP_DAYS must be a whole number of days" >&2
    exit 2
    ;;
esac

# Runs a POSIX sh script, read from stdin, inside the db container (see scripts/restore-drill.sh).
db_sh() {
  if [ -n "${MIZAN_DB_CONTAINER:-}" ]; then
    MSYS_NO_PATHCONV=1 docker exec -i "$MIZAN_DB_CONTAINER" sh -s -- "$@"
  else
    MSYS_NO_PATHCONV=1 docker compose -p "$PROJECT" exec -T db sh -s -- "$@"
  fi
}

name="mizan-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$dir"
dump="$dir/$name.dump"
roles="$dir/$name.roles.sql"
trap 'rm -f "$dump.partial" "$roles.partial"' EXIT

echo "==> pg_dump $DB as $OWNER -> $dump"
db_sh "$DB" "$OWNER" >"$dump.partial" <<'EOF'
set -eu
PGPASSWORD="${MIZAN_OWNER_PASSWORD:-}" pg_dump -U "$2" -d "$1" --format=custom
EOF
if [ "$(head -c 5 "$dump.partial")" != PGDMP ]; then
  echo "!! $dump.partial is not a pg_dump custom-format archive; nothing kept, nothing rotated" >&2
  exit 1
fi

echo "==> Role definitions (no passwords) -> $roles"
db_sh "$DB" "$OWNER" >"$roles.partial" <<'EOF'
set -eu
PGPASSWORD="${MIZAN_OWNER_PASSWORD:-}" pg_dumpall -U "$2" -l "$1" --roles-only --no-role-passwords
EOF

mv "$dump.partial" "$dump"
mv "$roles.partial" "$roles"

echo "==> Rotation: delete backups older than $keep_days days in $dir"
deleted=$(find "$dir" -maxdepth 1 -type f \( -name 'mizan-*.dump' -o -name 'mizan-*.roles.sql' -o -name 'mizan-*.partial' \) \
  -mtime +"$keep_days" -print -delete | wc -l | tr -d ' ')
echo "backup: OK ($dump, $(($(wc -c <"$dump") / 1024)) KiB; $deleted old file(s) deleted; keeping $keep_days days)"
