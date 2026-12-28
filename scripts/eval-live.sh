#!/usr/bin/env bash
# Scores a golden set against the LIVE model and bills the owner's account (r3.md 6.3). Owner's machine only; never CI.
#   EVAL_CONFIRM=yes bash scripts/eval-live.sh --use-case=template-draft|match-suggest [--split=heldout|dev] [--model=ID]
# Without EVAL_CONFIRM=yes it prints the worst-case cost and stops. The credential comes from the SDK's own chain; this
# script neither reads nor prints it. Results are append-only in eval/results; the table in eval/README.md is rebuilt.
set -euo pipefail
cd "$(dirname "$0")/.." || exit 1

if [ -n "${CI:-}" ]; then
  echo "eval-live: refuses to run in CI" >&2
  exit 1
fi
use_case=''
split=heldout
model=claude-opus-5-5
for arg in "$@"; do
  case "$arg" in
    --use-case=template-draft | --use-case=match-suggest) use_case="${arg#*=}" ;;
    --split=heldout | --split=dev) split="${arg#*=}" ;;
    --model=claude-*) model="${arg#*=}" ;;
    *)
      echo "eval-live: unknown argument $arg" >&2
      exit 2
      ;;
  esac
done
if [ -z "$use_case" ]; then
  echo "eval-live: --use-case=template-draft or --use-case=match-suggest is required" >&2
  exit 2
fi

node scripts/lib/eval-artifacts.mjs estimate "$use_case" "$split" "$model"
if [ "${EVAL_CONFIRM:-}" != yes ]; then
  echo "eval-live: nothing was called. Set EVAL_CONFIRM=yes to run and pay for it." >&2
  exit 1
fi

if [ -z "${JAVA_HOME:-}" ] && [ -d "C:/Program Files/Java/jdk-25.0.4.1" ]; then
  export JAVA_HOME="C:/Program Files/Java/jdk-25.0.4.1"
fi
export MAVEN_OPTS="${MAVEN_OPTS:--Xmx768m}"
heavy="${HEAVY_SH:-/d/Freelance/_shared/heavy.sh}"
runner=()
if [ -f "$heavy" ]; then runner=(bash "$heavy"); fi
root=$(pwd -W 2>/dev/null || pwd)
commit=$(git rev-parse --short HEAD 2>/dev/null || echo unknown)
mkdir -p "eval/$use_case/recordings" eval/results
export APP_AI_RECORD=true
export APP_AI_RECORD_DIR="$root/eval/$use_case/recordings"
export APP_AI_RECORD_COMMIT="$commit"

before=$(find eval/results -name '*.json' | wc -l)
(cd backend && ${runner[@]+"${runner[@]}"} ./mvnw -B test -Dgroups=eval-live "-Dtest=*LiveEval" \
  -Deval.confirm=yes "-Deval.useCase=$use_case" "-Deval.split=$split" "-Deval.model=$model" "-Deval.commit=$commit")
if [ "$(find eval/results -name '*.json' | wc -l)" -le "$before" ]; then
  echo "eval-live: FAIL (no result file was written)" >&2
  exit 1
fi
node scripts/lib/eval-artifacts.mjs table
