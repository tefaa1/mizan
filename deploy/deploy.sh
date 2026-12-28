#!/usr/bin/env bash
# Hosted demo deployment: prepared, not run by agents (deploying is a human task, PORTFOLIO 7). Without --apply it is a
# dry run: it checks the guards, prints the plan and never calls Docker. With --apply it builds, tags and pushes the
# three images, then starts them on a VPS through a remote Docker context, each step only when its variable asks for it.
#   bash deploy/deploy.sh --dry-run                                                       # guards and plan (default)
#   REGISTRY=registry.example.com/your-namespace bash deploy/deploy.sh --apply            # build, tag, push
#   REGISTRY=... DEPLOY_HOST=deploy@demo.example.com bash deploy/deploy.sh --apply         # ... then deploy over SSH
#   DEPLOY_HOST=deploy@demo.example.com bash deploy/deploy.sh --apply                     # the VPS builds the images
# Guards (r3.md 12), in both forms: APP_AI_MODE is mock or off, APP_DEMO_HOSTED is true, no ANTHROPIC_* variable in the
# settings file or the shell (the hosted demo only replays), and scripts/secret-scan.sh passes on the build context.
# Variables:
#   REGISTRY             registry and namespace of the images, no trailing slash. Unset: nothing is built or pushed here.
#   DEPLOY_HOST          user@host of the VPS (SSH key login, the user may run docker). Unset: nothing is deployed.
#   IMAGE_TAG            image tag (default: the commit's short hash, "-dirty-<time>" added for uncommitted changes, or
#                        manual-<UTC time> without a commit).
#   ENV_FILE             settings and secrets (default deploy/.env, made from deploy/.env.example).
#   DOCKER_CONTEXT_NAME  the Docker context used for DEPLOY_HOST (default mizan-vps, created when missing).
# Never runs "down" and never removes a volume: the hosted demo's database survives deployments. Steps: deploy/README.md.
set -euo pipefail
cd "$(dirname "$0")/.." || exit 1

apply=0
for arg in "$@"; do
  case "$arg" in
    --apply) apply=1 ;;
    --dry-run) apply=0 ;;
    *)
      echo "deploy: unknown argument $arg (--dry-run or --apply)" >&2
      exit 2
      ;;
  esac
done

REGISTRY="${REGISTRY:-}"
REGISTRY="${REGISTRY%/}"
DEPLOY_HOST="${DEPLOY_HOST:-}"
ENV_FILE="${ENV_FILE:-deploy/.env}"
CONTEXT="${DOCKER_CONTEXT_NAME:-mizan-vps}"
if [ "$apply" = 0 ] && [ ! -f "$ENV_FILE" ]; then ENV_FILE=deploy/.env.example; fi
FILES=(-f compose.yaml -f deploy/compose.prod.yaml --env-file "$ENV_FILE")

die() {
  echo "deploy: $1" >&2
  exit 1
}
# Git Bash would rewrite arguments that look like POSIX paths before docker.exe sees them.
docker_() { MSYS_NO_PATHCONV=1 docker "$@"; }

# What compose will use: the shell's value wins over the settings file, whose last line for a name wins.
setting() { # name
  if [ -n "${!1+set}" ]; then
    printf '%s' "${!1}"
  else
    sed -n "s/^[[:space:]]*\(export[[:space:]]\{1,\}\)\{0,1\}$1[[:space:]]*=[[:space:]]*//p" "$ENV_FILE" | tail -n 1 | tr -d "\r\"'" | sed 's/[[:space:]].*$//'
  fi
}
[ -f "$ENV_FILE" ] || die "$ENV_FILE not found: copy deploy/.env.example to $ENV_FILE and fill it in"
ai_mode=$(setting APP_AI_MODE)
case "$ai_mode" in mock | off) ;; *) die "APP_AI_MODE must be mock or off for a hosted demo, not '$ai_mode' (in $ENV_FILE)" ;; esac
[ "$(setting APP_DEMO_HOSTED)" = true ] || die "APP_DEMO_HOSTED must be true (in $ENV_FILE)"
if env | grep -q '^ANTHROPIC_'; then die "an ANTHROPIC_* variable is set in this shell: unset it, the hosted demo never calls a model"; fi
if grep -Eq '^[[:space:]]*(export[[:space:]]+)?ANTHROPIC_' "$ENV_FILE"; then die "$ENV_FILE sets an ANTHROPIC_* variable: remove it"; fi
bash scripts/secret-scan.sh || die "the build context holds a credential"
proof=web/public/proof/proof.json
if ! grep -Eq '"generated"[[:space:]]*:[[:space:]]*true' "$proof" 2>/dev/null; then
  echo "deploy: warning: $proof holds no generated results; run the gate and scripts/proof-artifacts.sh first" >&2
fi

now=$(date -u +%Y%m%dT%H%M%SZ)
if [ -z "${IMAGE_TAG:-}" ]; then
  # Only this folder's own repository counts (not one in a parent folder).
  if cdup=$(git rev-parse --show-cdup 2>/dev/null) && [ -z "$cdup" ] &&
    hash=$(git rev-parse --verify --short=12 HEAD 2>/dev/null); then
    IMAGE_TAG=$hash
    [ -z "$(git status --porcelain 2>/dev/null)" ] || IMAGE_TAG="$hash-dirty-$now"
  else
    IMAGE_TAG="manual-$now"
  fi
fi
export MIZAN_IMAGE_TAG="$IMAGE_TAG"
export MIZAN_IMAGE_PREFIX="${REGISTRY:+$REGISTRY/}"

push_plan="no (REGISTRY is not set)"
[ -z "$REGISTRY" ] || push_plan="yes, to $REGISTRY"
deploy_plan="no (DEPLOY_HOST is not set)"
[ -z "$DEPLOY_HOST" ] || deploy_plan="yes, to $DEPLOY_HOST through the Docker context $CONTEXT"
echo "deploy: plan"
echo "  settings       $ENV_FILE (AI mode $ai_mode)"
echo "  images         ${MIZAN_IMAGE_PREFIX}mizan-{db,api,web}:$IMAGE_TAG"
echo "  build and push $push_plan"
echo "  deploy         $deploy_plan"
if [ "$apply" = 0 ]; then
  echo "deploy: dry run, guards passed, nothing built, pushed or deployed. Add --apply to act."
  exit 0
fi
if [ -z "$REGISTRY" ] && [ -z "$DEPLOY_HOST" ]; then
  echo "deploy: nothing to do. Set REGISTRY and/or DEPLOY_HOST (deploy/README.md)."
  exit 0
fi

if grep -q '__SET_ME__' "$ENV_FILE"; then die "$ENV_FILE still contains __SET_ME__ placeholders"; fi
command -v docker >/dev/null || die "docker is not installed"

if [ -n "$REGISTRY" ]; then
  echo "==> Build the images (local Docker)"
  docker_ compose -p mizan "${FILES[@]}" build --pull
  echo "==> Push to $REGISTRY (run docker login first if the registry needs it)"
  docker_ compose -p mizan "${FILES[@]}" push
  echo "==> Image digests"
  for service in db api web; do
    docker_ image inspect -f '    {{index .RepoDigests 0}}' "${MIZAN_IMAGE_PREFIX}mizan-$service:$IMAGE_TAG"
  done
fi

if [ -n "$DEPLOY_HOST" ]; then
  endpoint="ssh://$DEPLOY_HOST"
  if current=$(docker_ context inspect "$CONTEXT" --format '{{.Endpoints.docker.Host}}' 2>/dev/null); then
    [ "$current" = "$endpoint" ] ||
      die "the Docker context $CONTEXT points to $current, not $endpoint (set DOCKER_CONTEXT_NAME or remove that context)"
  else
    echo "==> Create the Docker context $CONTEXT ($endpoint)"
    docker_ context create "$CONTEXT" --docker "host=$endpoint" >/dev/null
  fi
  remote=(docker_ --context "$CONTEXT" compose -p mizan "${FILES[@]}")
  if [ -n "$REGISTRY" ]; then
    echo "==> Pull on $DEPLOY_HOST"
    "${remote[@]}" pull
    echo "==> Start on $DEPLOY_HOST (the first start builds the seed template: allow several minutes)"
    "${remote[@]}" up -d --no-build --remove-orphans
  else
    echo "==> Build and start on $DEPLOY_HOST (REGISTRY unset: the VPS builds the images itself, which is slow)"
    "${remote[@]}" up -d --build --remove-orphans
  fi
  "${remote[@]}" ps
  echo "deploy: started $IMAGE_TAG on $DEPLOY_HOST. Check https://<your domain>/api/meta/ai (expects \"mode\":\"$ai_mode\")."
else
  echo "deploy: images pushed; set DEPLOY_HOST to start them on the VPS."
fi
