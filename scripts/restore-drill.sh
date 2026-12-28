#!/usr/bin/env bash
# Restore drill (PRODUCT 8.10, SPEC 5.2 and 8): proves that what a backup holds restores cleanly and still satisfies
# every ledger invariant. Runs against the running compose project "mizan" (bring it up first, for example with
# scripts/demo-gate.sh); it starts and stops no container.
#   1. pg_dump the mizan database inside the db container as the migration owner mizan_owner (custom format, as
#      scripts/backup.sh writes it);
#   2. create a scratch database in the same container;
#   3. pg_restore the dump into it as mizan_owner, in one transaction that stops at the first error;
#   4. run ledger.fn_invariant_report() as mizan_owner in the scratch database (every tenant: the owner bypasses RLS)
#      and print the rows;
#   and always (trap) drop the scratch database and the dump file.
# Only CREATE DATABASE and DROP DATABASE use the container's bootstrap superuser, over its local socket: mizan_owner is
# NOCREATEDB by design (db/init/01-mizan-owner.sql).
# Exit status: 0 when the report has rows and none shows a violation; 1 when a check reports violations, the function
# is missing, it returns no rows, or any step fails.
#   bash scripts/restore-drill.sh
#   MIZAN_DB_CONTAINER=<name> bash scripts/restore-drill.sh   # a Postgres container outside the compose project
set -euo pipefail
cd "$(dirname "$0")/.." || exit 1

PROJECT=mizan
DB=mizan
OWNER=mizan_owner
SCRATCH="mizan_drill_$(date -u +%Y%m%d%H%M%S)_$$"

# Runs a POSIX sh script, read from stdin, inside the db container with the given arguments. Scripts travel on stdin so
# that no argument looks like a path (Git Bash rewrites those for docker.exe; MSYS_NO_PATHCONV covers the rest).
db_sh() {
  if [ -n "${MIZAN_DB_CONTAINER:-}" ]; then
    MSYS_NO_PATHCONV=1 docker exec -i "$MIZAN_DB_CONTAINER" sh -s -- "$@"
  else
    MSYS_NO_PATHCONV=1 docker compose -p "$PROJECT" exec -T db sh -s -- "$@"
  fi
}

started=$SECONDS
verdict=FAIL
detail="stopped early"
touched=0 # 1 once the scratch database or the dump file may exist

fail() {
  detail=$1
  echo "!! $1" >&2
  exit 1
}

cleanup() {
  local status=$?
  trap - EXIT
  if [ "$touched" = 1 ]; then
    if db_sh "$SCRATCH" <<'EOF'
set -eu
PGOPTIONS='-c client_min_messages=warning' PGPASSWORD="${POSTGRES_PASSWORD:-}" \
  psql -X -q -v ON_ERROR_STOP=1 -U "${POSTGRES_USER:-postgres}" -d postgres \
  -c "drop database if exists \"$1\" with (force)"
rm -f "/tmp/$1.dump"
EOF
    then
      echo "    dropped the scratch database $SCRATCH and removed its dump"
    else
      echo "!! could not drop the scratch database $SCRATCH: drop it by hand (docs/runbook.md, restore drill)" >&2
      verdict=FAIL
      detail="$detail; scratch database left behind"
      [ "$status" -ne 0 ] || status=1
    fi
  fi
  echo "restore-drill: $verdict ($detail; $((SECONDS - started)) s)"
  exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

if [ -n "${MIZAN_DB_CONTAINER:-}" ]; then where="container $MIZAN_DB_CONTAINER"; else where="compose project $PROJECT, service db"; fi
echo "==> Database $DB ($where)"
db_sh "$DB" "$OWNER" <<'EOF' || fail "the database does not answer (is the stack up?)"
set -eu
PGPASSWORD="${MIZAN_OWNER_PASSWORD:-}" psql -X -qtA -v ON_ERROR_STOP=1 -U "$2" -d "$1" \
  -c "select '    ' || split_part(version(), ' on ', 1) || ', ' || pg_size_pretty(pg_database_size(current_database()))"
PGPASSWORD="${POSTGRES_PASSWORD:-}" psql -X -qtA -v ON_ERROR_STOP=1 -U "${POSTGRES_USER:-postgres}" -d postgres \
  -c "select '    note: scratch database left by an earlier run: ' || datname from pg_database where datname like 'mizan\_drill\_%'"
EOF

echo "==> 1/4 pg_dump $DB as $OWNER (custom format, inside the container)"
touched=1
t=$SECONDS
db_sh "$SCRATCH" "$DB" "$OWNER" <<'EOF' || fail "pg_dump failed"
set -eu
PGPASSWORD="${MIZAN_OWNER_PASSWORD:-}" pg_dump -U "$3" -d "$2" --format=custom --file="/tmp/$1.dump"
echo "    /tmp/$1.dump: $(du -k "/tmp/$1.dump" | cut -f1) KiB"
EOF
dump_s=$((SECONDS - t))

echo "==> 2/4 Create the scratch database $SCRATCH (owner $OWNER)"
db_sh "$SCRATCH" "$OWNER" <<'EOF' || fail "could not create the scratch database"
set -eu
PGPASSWORD="${POSTGRES_PASSWORD:-}" psql -X -q -v ON_ERROR_STOP=1 -U "${POSTGRES_USER:-postgres}" -d postgres \
  -c "create database \"$1\" with owner \"$2\" template template0"
EOF

echo "==> 3/4 pg_restore into $SCRATCH as $OWNER (one transaction, stops at the first error)"
t=$SECONDS
db_sh "$SCRATCH" "$OWNER" <<'EOF' || fail "pg_restore failed"
set -eu
PGPASSWORD="${MIZAN_OWNER_PASSWORD:-}" pg_restore -U "$2" -d "$1" --single-transaction --exit-on-error "/tmp/$1.dump"
EOF
restore_s=$((SECONDS - t))

echo "==> 4/4 select tenant_id, check_id, description, violations from ledger.fn_invariant_report()"
report=$(db_sh "$SCRATCH" "$OWNER" <<'EOF'
set -eu
export PGPASSWORD="${MIZAN_OWNER_PASSWORD:-}"
present=$(psql -X -qtA -v ON_ERROR_STOP=1 -U "$2" -d "$1" \
  -c "select to_regprocedure('ledger.fn_invariant_report()') is not null")
if [ "$present" != t ]; then
  echo "DRILL_RESULT missing"
  exit 0
fi
psql -X -q -v ON_ERROR_STOP=1 -U "$2" -d "$1" <<'SQL'
create temp table drill_report as
  select tenant_id, check_id, description, violations from ledger.fn_invariant_report();
select tenant_id, check_id, description, violations from drill_report order by tenant_id, check_id;
select count(*) as n_rows, count(*) filter (where violations is distinct from 0) as n_failing,
       coalesce(sum(violations), 0) as n_violations, count(distinct tenant_id) as n_tenants
  from drill_report \gset
\echo DRILL_RESULT :n_rows :n_failing :n_violations :n_tenants
SQL
EOF
) || fail "the invariant report failed in the restored database"
printf '%s\n' "$report" | grep -v '^DRILL_RESULT' || true
result=$(printf '%s\n' "$report" | grep '^DRILL_RESULT' | tail -n 1 || true)
read -r _ rows failing violations tenants <<<"$result" || true
case "${rows:-}" in
  missing) fail "ledger.fn_invariant_report() does not exist in the restored database (SPEC 5.2)" ;;
  '' | *[!0-9]*) fail "the invariant report printed no result line" ;;
esac
[ "$rows" -gt 0 ] || fail "ledger.fn_invariant_report() returned no rows: nothing was checked"
[ "$failing" -eq 0 ] || fail "$failing of $rows rows report violations ($violations in total; tenants checked: $tenants)"

verdict=PASS
detail="$rows rows, tenants checked: $tenants, 0 violations; pg_dump ${dump_s} s, pg_restore ${restore_s} s"
