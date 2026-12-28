#!/usr/bin/env bash
# Builds web/public/proof/proof.json (SPEC 8.1: the Proof page renders nothing else) from the stamped artifacts of the
# last build: Surefire and Failsafe reports, the vitest and Playwright JSON reports, rls-coverage.json,
# invariants-seed.json and the day-1 spike artifacts. A missing artifact becomes null values with a "missing" note,
# never an invented number. The work is done by scripts/lib/proof-artifacts.mjs (inputs and shape in its header).
# Run it after a full build: ./mvnw verify in backend/, scripts/spikes.sh, scripts/demo-gate.sh.
#   bash scripts/proof-artifacts.sh                 # writes web/public/proof/proof.json
#   bash scripts/proof-artifacts.sh --dry-run       # prints the JSON on stdout instead of writing proof.json
#   bash scripts/proof-artifacts.sh --no-vitest     # does not run vitest when its report is missing
#   bash scripts/proof-artifacts.sh --strict        # exits 1 when any input is missing
#   bash scripts/proof-artifacts.sh --out=FILE      # writes FILE instead of web/public/proof/proof.json
# When web/target/vitest-report.json is missing, this runs vitest to produce it (light: no heavy.sh needed).
set -euo pipefail
cd "$(dirname "$0")/.." || exit 1

run_vitest=1
node_args=()
for arg in "$@"; do
  case "$arg" in
    --dry-run) node_args+=(--stdout) ;;
    --no-vitest) run_vitest=0 ;;
    --strict) node_args+=(--strict) ;;
    --out=?*) node_args+=(--out "${arg#--out=}") ;;
    -h | --help)
      awk 'NR > 1 { if (!/^#/) exit; print }' "$0"
      exit 0
      ;;
    *)
      echo "proof-artifacts: unknown argument $arg (see --help)" >&2
      exit 2
      ;;
  esac
done

report=web/target/vitest-report.json
if [ ! -f "$report" ] && [ "$run_vitest" = 1 ]; then
  if [ -f web/node_modules/vitest/package.json ]; then
    echo "==> $report is missing: cd web && npx vitest run --reporter=json --outputFile=../$report" >&2
    mkdir -p web/target
    # vitest exits non-zero when a test fails; the report records that too, so carry on and read it.
    (cd web && npx vitest run --reporter=json --outputFile=../web/target/vitest-report.json) >&2 ||
      echo "    vitest exited with status $?; its report is used if it wrote one" >&2
  else
    echo "==> $report is missing and web/node_modules has no vitest (npm ci in web/ first): webUnit stays missing" >&2
  fi
fi

node scripts/lib/proof-artifacts.mjs ${node_args[@]+"${node_args[@]}"}
