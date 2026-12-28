#!/usr/bin/env bash
# Runs the bench harness (r3.md 8.3, app.mizan.bench.ProofBench) against a Postgres container of its own and writes the
# stamped result to proof/bench/<date>-<host>.json, which scripts/proof-artifacts.sh publishes on the Proof page. Run by
# the owner or integrator on a quiet machine. Do not wrap it in heavy.sh: it takes one slot itself.
#   bash scripts/bench.sh                 # refuses to start while any other heavy slot is held
#   bash scripts/bench.sh --contended     # runs anyway; the result is stamped quiet: false and never shows a pass
# The harness measures on the demo seed. The scale pack is not built, so items whose target is written for it carry no
# verdict, and items the harness does not measure are listed as missing.
# Environment: JAVA_HOME, MAVEN_OPTS (default -Xmx768m), HEAVY_SH, HEAVY_SLOT_DIR, BENCH_HOST (label, default dev).
set -euo pipefail
cd "$(dirname "$0")/.." || exit 1

contended=0
case "${1:-}" in
  '') ;;
  --contended) contended=1 ;;
  -h | --help)
    awk 'NR > 1 { if (!/^#/) exit; print }' "$0"
    exit 0
    ;;
  *)
    echo "bench: unknown argument $1 (see --help)" >&2
    exit 2
    ;;
esac

slots="${HEAVY_SLOT_DIR:-/d/Freelance/.heavy-slots}"
heavy="${HEAVY_SH:-/d/Freelance/_shared/heavy.sh}"
held() { find "$slots" -maxdepth 1 -name 'slot-*' 2>/dev/null | wc -l; }
if [ "$(held)" -gt 0 ] && [ "$contended" = 0 ]; then
  echo "bench: another heavy job holds a slot in $slots; wait, or pass --contended" >&2
  exit 1
fi

if [ -z "${JAVA_HOME:-}" ] && [ -d "C:/Program Files/Java/jdk-25.0.4.1" ]; then
  export JAVA_HOME="C:/Program Files/Java/jdk-25.0.4.1"
fi
export MAVEN_OPTS="${MAVEN_OPTS:--Xmx768m}"
own=0
runner=()
if [ -f "$heavy" ]; then
  runner=(bash "$heavy")
  own=1
fi

raw=backend/target/bench/raw.json
log=backend/target/bench.log
marker=backend/target/bench/.contended
mkdir -p backend/target/bench
rm -f "$raw" "$marker"
if [ "$contended" = 1 ]; then touch "$marker"; fi
# Another job may start during the run: sample the slots, and one sighting makes the run contended.
(while :; do
  if [ "$(held)" -gt "$own" ]; then touch "$marker"; fi
  sleep 10
done) &
sampler=$!
trap 'kill "$sampler" 2>/dev/null || true' EXIT

echo "==> ./mvnw test -Dtest=ProofBench (log: $log)"
status=0
(cd backend && ${runner[@]+"${runner[@]}"} ./mvnw -B -ntp test -Dtest=ProofBench) >"$log" 2>&1 || status=$?
if [ "$status" -ne 0 ] || [ ! -f "$raw" ]; then
  tail -n 60 "$log" >&2
  echo "bench: FAIL (Maven status $status)" >&2
  exit 1
fi

out="proof/bench/$(date +%F)-${BENCH_HOST:-dev}.json"
args=(--bench "$raw" --out "$out")
if [ -f "$marker" ]; then args+=(--contended); fi
node scripts/lib/proof-artifacts.mjs "${args[@]}"
if [ -f "$marker" ]; then echo "bench: contended run (quiet: false), shown without a verdict"; fi
