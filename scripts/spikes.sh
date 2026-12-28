#!/usr/bin/env bash
# Day-1 spikes (SPEC 8, PRODUCT 11): runs the JUnit tests tagged "spike" (@Tag("spike"): plain tests through Surefire,
# Testcontainers tests through Failsafe) through the machine-wide RAM limiter, then lists the stamped artifacts they
# wrote (backend/target/artifacts/spike-*.json). A missed target is reported as measured, never tuned away.
#   bash scripts/spikes.sh                                      # the integrated backend/
#   bash scripts/spikes.sh --backend .lanes/ledger/backend      # a lane's copy
#   bash scripts/spikes.sh -- -Dit.test='app.mizan.ledger.**'   # extra Maven arguments after --
# -Dgroups=spike selects the tagged tests in both plugins. If the default build should skip the spikes, the pom must
# exclude the tag in a way -Dgroups lifts: <excludedGroups>spike</excludedGroups> for Surefire and Failsafe inside a
# profile that is active only without the property (<activation><property><name>!groups</name></property>).
# Maven output: <backend>/target/spikes.log. Environment: JAVA_HOME (default: the JDK 25 path of _shared/STACK_NOTES.md
# when it exists), MAVEN_OPTS (default -Xmx768m), HEAVY_SH (default /d/Freelance/_shared/heavy.sh; skipped when absent).
set -euo pipefail
cd "$(dirname "$0")/.." || exit 1

backend=backend
while [ $# -gt 0 ]; do
  case "$1" in
    --backend)
      backend=${2:?--backend needs a folder}
      shift 2
      ;;
    --)
      shift
      break
      ;;
    -h | --help)
      awk 'NR > 1 { if (!/^#/) exit; print }' "$0"
      exit 0
      ;;
    *)
      echo "spikes: unknown argument $1 (extra Maven arguments go after --)" >&2
      exit 2
      ;;
  esac
done
[ -f "$backend/mvnw" ] || {
  echo "spikes: no mvnw in $backend" >&2
  exit 2
}

if [ -z "${JAVA_HOME:-}" ] && [ -d "C:/Program Files/Java/jdk-25.0.4.1" ]; then
  export JAVA_HOME="C:/Program Files/Java/jdk-25.0.4.1"
fi
export MAVEN_OPTS="${MAVEN_OPTS:--Xmx768m}"
heavy="${HEAVY_SH:-/d/Freelance/_shared/heavy.sh}"
runner=()
if [ -f "$heavy" ]; then
  runner=(bash "$heavy")
else
  echo "spikes: $heavy not found, running without the RAM limiter" >&2
fi

artifacts="$backend/target/artifacts"
log="$backend/target/spikes.log"
marker="$backend/target/.spikes-started"
mkdir -p "$backend/target"
touch "$marker"

echo "==> ./mvnw -B verify -Dgroups=spike in $backend (log: $log)"
status=0
(cd "$backend" && ${runner[@]+"${runner[@]}"} ./mvnw -B -ntp verify -Dgroups=spike "$@") >"$log" 2>&1 || status=$?
# The per-plugin totals ("Tests run: n, Failures: n, Errors: n, Skipped: n" without a class name).
grep -E '^\[[A-Z]+\] Tests run: [0-9]+, Failures: [0-9]+, Errors: [0-9]+, Skipped: [0-9]+$' "$log" |
  sed 's/^/    /' || echo "    (no test totals in the log)"
if [ "$status" -ne 0 ]; then
  echo "!! Maven exited with status $status; the end of $log:" >&2
  tail -n 60 "$log" >&2
fi

echo "==> Spike artifacts in $artifacts"
shopt -s nullglob
files=("$artifacts"/spike-*.json)
if [ ${#files[@]} -eq 0 ]; then
  echo "    none: are the spike tests tagged @Tag(\"spike\") and writing to target/artifacts/spike-<a|b|c|d>-*.json?"
else
  for file in "${files[@]}"; do
    if [ "$file" -nt "$marker" ]; then age="written by this run"; else age="older than this run"; fi
    printf '    %-36s %7s bytes  %s\n' "$(basename "$file")" "$(wc -c <"$file" | tr -d ' ')" "$age"
  done
  node scripts/lib/proof-artifacts.mjs --spikes --artifacts "$artifacts" || true
fi
rm -f "$marker"
echo "spikes: Maven status $status, ${#files[@]} spike artifact(s) in $artifacts"
exit "$status"
