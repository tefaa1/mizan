#!/usr/bin/env bash
# Counts the traces AI work leaves in the running mizan stack's database (r3.md 10) and fails when they are not what
# the stack's mode allows. Run it after the tours; scripts/demo-gate.sh does.
#   bash scripts/assert-ai-silence.sh                  # AI off: every count must be zero
#   bash scripts/assert-ai-silence.sh --mock-only      # mock: no LIVE row, exactly the R3 @mock tour's three calls
#   ... --json=FILE                                    # also writes the counts (for e2e/artifacts/tour-matrix.json)
# The query runs inside the db container as its bootstrap superuser over the local socket: the business tables force
# row level security even for their owner, so mizan_owner would count zero whatever they hold.
set -euo pipefail
cd "$(dirname "$0")/.." || exit 1

mode=off
json=""
for arg in "$@"; do
  case "$arg" in
    --mock-only) mode=mock ;;
    --json=?*) json="${arg#--json=}" ;;
    *)
      echo "assert-ai-silence: unknown argument $arg" >&2
      exit 2
      ;;
  esac
done

# shellcheck disable=SC2016 # the variables are the container's
counts=$(
  MSYS_NO_PATHCONV=1 docker compose -p mizan exec -T db \
    sh -c 'psql -X -qtA -F " " -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' <<'SQL'
select 'ai_call', count(*) from ai.ai_call
union all select 'ai_trace_event', count(*) from ai.ai_trace_event
union all select 'bank_line_suggestion', count(*) from banking.bank_line where ai_suggestion is not null
union all select 'import_file_draft', count(*) from intake.import_file where ai_draft_state is not null
union all select 'work_item', count(*) from public.work_item
          where type in ('intake.draft-template', 'banking.suggest-matches')
union all select 'live_call', count(*) from ai.ai_call where mode = 'LIVE'
union all select 'template_draft', count(*) from ai.ai_call where use_case = 'template-draft'
union all select 'match_suggest', count(*) from ai.ai_call where use_case = 'match-suggest'
union all select 'not_authored_or_costed', count(*) from ai.ai_call
          where provenance <> 'authored' or cost_usd_micros is not null;
SQL
) || {
  echo "assert-ai-silence: FAIL (could not read the counts; is the stack up and migrated to R3?)" >&2
  exit 1
}
counts=$(tr -d '\r' <<<"$counts")
[ "$(wc -l <<<"$counts")" -eq 9 ] || {
  echo "assert-ai-silence: FAIL (unexpected answer: $counts)" >&2
  exit 1
}

status=0
expect() { # name expected
  local actual
  actual=$(awk -v name="$1" '$1 == name { print $2 }' <<<"$counts")
  if [ "$actual" != "$2" ]; then
    echo "!! $1: $actual rows, expected $2" >&2
    status=1
  fi
}
if [ "$mode" = off ]; then
  while read -r name _; do expect "$name" 0; done <<<"$counts"
else
  expect live_call 0
  expect template_draft 2
  expect match_suggest 1
  expect not_authored_or_costed 0
fi

if [ -n "$json" ]; then
  mkdir -p "$(dirname "$json")"
  awk -v mode="$mode" 'BEGIN { printf "{\"mode\":\"%s\"", mode } { printf ",\"%s\":%s", $1, $2 } END { print "}" }' \
    <<<"$counts" >"$json"
fi
summary=$(paste -sd ',' - <<<"$counts")
if [ "$status" -eq 0 ]; then echo "assert-ai-silence: PASS ($mode: $summary)"; else echo "assert-ai-silence: FAIL ($mode: $summary)"; fi
exit "$status"
