#!/usr/bin/env bash
# Replays the stored AI answers (fixtures and recordings) through the real validators and fails on any changed verdict
# (r3.md 6.3). No key, no network, no stack. With authored fixtures only it tests the validators, not the model.
#   bash scripts/eval-replay.sh        # writes backend/target/artifacts/eval-replay.json
# Do not wrap it in heavy.sh: it takes one slot itself when the limiter exists.
# Environment: JAVA_HOME, MAVEN_OPTS (default -Xmx768m), HEAVY_SH.
set -euo pipefail
cd "$(dirname "$0")/.." || exit 1

if [ -z "${JAVA_HOME:-}" ] && [ -d "C:/Program Files/Java/jdk-25.0.4.1" ]; then
  export JAVA_HOME="C:/Program Files/Java/jdk-25.0.4.1"
fi
export MAVEN_OPTS="${MAVEN_OPTS:--Xmx768m}"
heavy="${HEAVY_SH:-/d/Freelance/_shared/heavy.sh}"
runner=()
if [ -f "$heavy" ]; then runner=(bash "$heavy"); fi

rm -f backend/target/artifacts/eval-replay*.json
(cd backend && ${runner[@]+"${runner[@]}"} ./mvnw -B test -Dgroups=eval)
node scripts/lib/eval-artifacts.mjs merge
