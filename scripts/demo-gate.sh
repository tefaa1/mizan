#!/usr/bin/env bash
# Demo gate, the definition of done of a release or milestone (PORTFOLIO 5.5-5.6): wipe the mizan stack, rebuild it
# from scratch, wait until the API is ready (seed template built and frozen, sandbox pool warm: SPEC 3.5), then run the
# AI matrix (r3.md 10) in one call and print one summary line:
#   off    APP_AI_MODE=off: e2e/tests and the five tours (R3's @off run), then scripts/assert-ai-silence.sh (all zero)
#   mock   the api container again with APP_AI_MODE=mock on the same database: the R3 tour's @mock run, then
#          scripts/assert-ai-silence.sh --mock-only (no live call, exactly the tour's three replays)
# Both runs always happen, so one build reports every failure. No mode needs or accepts a key.
#   bash scripts/demo-gate.sh                       # local: the installed Microsoft Edge
#   PW_PROJECT=chromium bash scripts/demo-gate.sh   # CI: Playwright's Chromium
#   GATE_MODES=mock bash scripts/demo-gate.sh       # one row of the matrix (CI runs off and mock in separate jobs)
# On the shared machine the caller wraps the whole gate in the RAM limiter (never nest heavy.sh inside this script):
#   bash /d/Freelance/_shared/heavy.sh bash scripts/demo-gate.sh
#
# Environment: GATE_MODES (default "off mock"; APP_AI_MODE is set from it, never read), APP_AUTH_MODE (default demo),
# PW_PROJECT (default edge), MIZAN_BASE_URL (default http://localhost:3002, nginx), MIZAN_API_URL (default
# http://127.0.0.1:8082, the API's loopback port from compose.yaml), READY_TIMEOUT_S (default 900).
# Outputs: e2e/artifacts/playwright-report.json (the off run, read by scripts/proof-artifacts.sh),
# e2e/artifacts/playwright-report-mock.json, e2e/artifacts/tour-matrix.json, HTML reports in e2e/playwright-report/ and
# e2e/playwright-report/mock/, traces of failures in e2e/test-results/. The stack stays up afterwards in the last mode
# that ran (inspection, scripts/restore-drill.sh).
set -euo pipefail
cd "$(dirname "$0")/.." || exit 1

PROJECT=mizan
BASE_URL="${MIZAN_BASE_URL:-http://localhost:3002}"
API_URL="${MIZAN_API_URL:-http://127.0.0.1:8082}"
PW_PROJECT="${PW_PROJECT:-edge}"
READY_TIMEOUT_S="${READY_TIMEOUT_S:-900}"
read -ra modes <<<"${GATE_MODES:-off mock}"
for mode in "${modes[@]}"; do
  case "$mode" in off | mock) ;; *)
    echo "demo-gate: GATE_MODES may hold off and mock, not $mode" >&2
    exit 2
    ;;
  esac
done
# compose.yaml passes no ANTHROPIC_* variable to the api; dropping them here keeps every child process clean as well.
for name in $(compgen -e | grep '^ANTHROPIC_' || true); do unset "$name"; done
export APP_AI_MODE="${modes[0]}"
export APP_AUTH_MODE="${APP_AUTH_MODE:-demo}"
# The @mock run needs feature B on and the authored fixtures; with AI off neither variable has an effect.
export APP_AI_FEATURES_MATCH_SUGGEST=true
export APP_AI_MOCK_PREFER=authored

gate_started=$SECONDS
since() { local s=$((SECONDS - $1)); printf '%dm%02ds' $((s / 60)) $((s % 60)); }
# Git Bash rewrites arguments that look like POSIX paths before docker.exe sees them; this turns that off.
dc() { MSYS_NO_PATHCONV=1 docker compose -p "$PROJECT" "$@"; }
api_health() {
  docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "$1" 2>/dev/null || echo unknown
}
fail() {
  echo "!! $1" >&2
  dc ps -a >&2 || true
  dc logs --no-color --tail=150 api >&2 || true
  echo "demo-gate: FAIL ($1; total $(since "$gate_started"))"
  exit 1
}

# Waits until the API is ready and its container is healthy; sets ready_took.
wait_api() {
  echo "==> Wait for API readiness (up to $((READY_TIMEOUT_S / 60)) min)"
  # Read on the API's own port, not through nginx: web/nginx.conf proxies only /api/, and its SPA fallback would answer
  # /actuator/health/readiness with index.html and status 200. When that port is not published, the container's
  # healthcheck (the same readiness probe, compose.yaml) decides.
  local api_id ready_started next_report waited state health body readiness last_log
  local status_re='"status"[[:space:]]*:[[:space:]]*"([A-Z_]+)"'
  api_id=$(dc ps -q api)
  [ -n "$api_id" ] || fail "the api container was not created"
  ready_started=$SECONDS
  next_report=0
  while :; do
    waited=$((SECONDS - ready_started))
    state=$(docker inspect -f '{{.State.Status}}' "$api_id" 2>/dev/null || echo gone)
    health=$(api_health "$api_id")
    body=$(curl -s --max-time 5 "$API_URL/actuator/health/readiness" 2>/dev/null || true)
    if [[ $body =~ $status_re ]]; then
      readiness=${BASH_REMATCH[1]}
    elif [ -n "$body" ]; then
      readiness=unexpected-answer
    else
      readiness=unreachable
    fi
    if [ "$readiness" = UP ] || { [ "$readiness" = unreachable ] && [ "$health" = healthy ]; }; then
      ready_took=$(since "$ready_started")
      echo "    ready after $ready_took (readiness $readiness, container health $health)"
      break
    fi
    [ "$state" = running ] || fail "the api container is $state while starting"
    [ "$waited" -lt "$READY_TIMEOUT_S" ] || fail "the API was not ready after $(since "$ready_started")"
    if [ "$waited" -ge "$next_report" ]; then
      last_log=$(dc logs --no-color --tail=1 api 2>/dev/null | tail -n 1 | cut -c1-150 || true)
      printf '    %s  readiness %s, health %s | %s\n' "$(since "$ready_started")" "$readiness" "$health" "$last_log"
      next_report=$((next_report + 30))
    fi
    sleep 3
  done
  # compose starts web once the api container's healthcheck (every 5 s) agrees with the readiness seen above.
  for _ in $(seq 1 30); do
    case "$(api_health "$api_id")" in healthy | none) break ;; esac
    sleep 2
  done
}

# Waits until nginx serves the SPA and reaches the API behind it.
wait_web() {
  local i
  for i in $(seq 1 30); do
    if curl -fsS --max-time 5 -o /dev/null "$BASE_URL/" 2>/dev/null &&
      curl -fsS --max-time 5 -o /dev/null "$BASE_URL/api/meta/ai" 2>/dev/null; then return; fi
    [ "$i" -lt 30 ] || fail "nginx did not answer at $BASE_URL/ and $BASE_URL/api/meta/ai"
    sleep 2
  done
}

# One row of the matrix against the running stack: Playwright, then the AI rows in the database, then the matrix file.
run_mode() { # off|mock
  local mode=$1 suffix="" select=(--grep-invert '@mock|@record') silence=(--json="e2e/artifacts/ai-rows-$1.json")
  local answer summary report pw=0 counted=0 silent=0 matrix=0
  if [ "$mode" = mock ]; then
    suffix=-mock
    select=(--grep '@mock')
    silence+=(--mock-only)
  fi
  answer=$(curl -sS --max-time 5 "$BASE_URL/api/meta/ai" 2>&1 | head -c 400 || true)
  echo "    GET /api/meta/ai -> $answer"
  [[ $answer == *"\"mode\":\"$mode\""* ]] || fail "the stack does not run with AI $mode: does compose.yaml pass APP_AI_MODE through?"

  report="e2e/artifacts/playwright-report$suffix.json"
  # Results of an earlier run must not survive a crashed one.
  rm -f "$report" "e2e/artifacts/ai-rows-$mode.json"
  echo "==> Playwright ($PW_PROJECT), AI $mode"
  # e2e/playwright.config.ts decides what can run (tests/ and tours/) and names the reports by MIZAN_AI_STACK.
  (cd e2e && MIZAN_AI_STACK="$mode" MIZAN_BASE_URL="$BASE_URL" PLAYWRIGHT_HTML_OPEN=never \
    npx playwright test --project="$PW_PROJECT" "${select[@]}") || pw=$?
  # Counts from the JSON report. The off run must reach every file of e2e/tours (--all); the mock run only the R3 tour.
  if [ "$mode" = off ]; then
    summary=$(node scripts/lib/playwright-summary.mjs "$report" e2e/tours --all) || counted=$?
  else
    summary=$(node scripts/lib/playwright-summary.mjs "$report" e2e/tours 2>/dev/null) || counted=$?
  fi
  echo "==> AI rows after the $mode run"
  bash scripts/assert-ai-silence.sh "${silence[@]}" || silent=$?
  node scripts/lib/tour-matrix.mjs "$mode" "$report" "e2e/artifacts/ai-rows-$mode.json" e2e/artifacts/tour-matrix.json || matrix=$?

  if [ "$((pw + counted + silent + matrix))" -eq 0 ]; then
    results+="; AI $mode: $summary"
  else
    verdict=FAIL
    results+="; AI $mode FAILED: $summary [playwright $pw, summary $counted, AI rows $silent, matrix $matrix]"
  fi
}

echo "==> Clean state (compose project $PROJECT only)"
dc down -v --remove-orphans

echo "==> Build and start db and api (APP_AI_MODE=$APP_AI_MODE, APP_AUTH_MODE=$APP_AUTH_MODE)"
dc build
# web waits for a healthy api (depends_on), and compose gives up on a dependency as soon as its healthcheck reports
# unhealthy, which a long seed build can cause. So the gate starts db and api, waits for readiness itself, then web.
dc up -d db api
wait_api
first_ready=$ready_took

echo "==> Start web ($BASE_URL)"
dc up -d web || fail "compose could not start web"
wait_web
printf '    GET /api/meta/auth -> %s\n' "$(curl -sS --max-time 5 "$BASE_URL/api/meta/auth" 2>&1 | head -c 200 || true)"
[ -d e2e/node_modules ] || (cd e2e && npm ci)

verdict=PASS
results=""
rm -f e2e/artifacts/tour-matrix.json
for mode in "${modes[@]}"; do
  if [ "$mode" != "$APP_AI_MODE" ]; then
    # Same images and database: the mode is a start-up switch and the seed does not depend on it. The new api container
    # also starts with an empty sandbox rate limiter (10 new sandboxes per client per hour, kept in memory).
    echo "==> Restart the api with APP_AI_MODE=$mode"
    export APP_AI_MODE="$mode"
    dc up -d --no-deps --force-recreate api
    wait_api
    # nginx looked the api's address up when it started.
    dc restart web
    wait_web
  fi
  run_mode "$mode"
done

echo "demo-gate: $verdict (stack ready in $first_ready; playwright $PW_PROJECT$results; total $(since "$gate_started"))"
if [ "$verdict" = FAIL ]; then
  echo "    HTML reports: e2e/playwright-report/index.html, e2e/playwright-report/mock/; traces: e2e/test-results/" >&2
  exit 1
fi
