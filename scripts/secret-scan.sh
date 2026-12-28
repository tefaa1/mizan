#!/usr/bin/env bash
# Fails when a file that would be committed or built into an image holds an API credential (r3.md 10). Prints file
# names and line numbers only, never the matching text.
#   bash scripts/secret-scan.sh
# Scans tracked and untracked-but-not-ignored files in a git checkout, else every file outside build output; the AI
# fixtures, eval/ and proof.json are scanned even when ignored. Rules:
#   1. an Anthropic key literal (sk-ant-...);
#   2. a literal value assigned to ANTHROPIC_API_KEY or ANTHROPIC_AUTH_TOKEN (a ${VARIABLE} reference is not one);
#   3. an x-api-key or authorization field in a fixture, a recording or an eval file.
set -euo pipefail
cd "$(dirname "$0")/.." || exit 1

FIXTURES=(backend/src/main/resources/ai-fixtures eval web/public/proof/proof.json)
list=$(mktemp)
fixture_list=$(mktemp)
trap 'rm -f "$list" "$fixture_list"' EXIT

for path in "${FIXTURES[@]}"; do
  if [ -e "$path" ]; then find "$path" -type f -print0; fi
done >"$fixture_list"
if cdup=$(git rev-parse --show-cdup 2>/dev/null) && [ -z "$cdup" ]; then
  # Deleted-but-tracked files are listed too; the existence test below drops them.
  git ls-files -z --cached --others --exclude-standard
else
  find . \( -name node_modules -o -name target -o -name .lanes -o -name .git -o -name dist -o -name test-results \
    -o -name playwright-report \) -prune -o -type f -print0
fi | while IFS= read -r -d '' file; do
  if [ -f "$file" ]; then printf '%s\0' "$file"; fi
done >"$list"
cat "$fixture_list" >>"$list"
files=$(tr -cd '\0' <"$list" | wc -c)
[ "$files" -gt 0 ] || {
  echo "secret-scan: FAIL (no files found to scan)" >&2
  exit 1
}

status=0
scan() { # rule, file list, grep options and pattern
  local rule=$1 from=$2 hits code=0
  shift 2
  # -I skips binaries; the matching text is cut off so a leak is never copied into a log.
  hits=$(xargs -0 grep -HnIE "$@" <"$from" 2>/dev/null) || code=$?
  # grep's 1 (no match) reaches us as xargs' 123; anything else is a real failure.
  case "$code" in 0 | 1 | 123) ;; *)
    echo "secret-scan: FAIL (could not scan: status $code)" >&2
    exit 1
    ;;
  esac
  if [ -n "$hits" ]; then
    echo "!! $rule:" >&2
    cut -d: -f1,2 <<<"$hits" | sort -u | sed 's/^/     /' >&2
    status=1
  fi
}
scan "an Anthropic key literal" "$list" -e 'sk-ant-[A-Za-z0-9_-]{20,}'
scan "a value assigned to an Anthropic credential variable" "$list" \
  -e 'ANTHROPIC_(API_KEY|AUTH_TOKEN)"?[[:space:]]*[=:][[:space:]]*["'"'"']?[A-Za-z0-9_-]{8,}'
if [ -s "$fixture_list" ]; then
  scan "a credential header in a fixture, recording or eval file" "$fixture_list" -i -e '"(x-api-key|authorization)"[[:space:]]*:'
fi

if [ "$status" -eq 0 ]; then echo "secret-scan: PASS ($files files)"; else echo "secret-scan: FAIL"; fi
exit "$status"
