# Hosted demo: prepared, not deployed

This folder holds everything needed to run Mizan's public demo on one VPS. Nothing here has been run against a server:
deploying is a human task, and the first deployment is also the first test of these files (check the "Verify" list).
No real host names or secrets appear anywhere; `demo.example.com`, `registry.example.com/your-namespace` and
`deploy@demo.example.com` are placeholders.

| File | What |
|---|---|
| `compose.prod.yaml` | Override on top of `compose.yaml`: ports, secrets, demo settings, limits, restart policies |
| `.env.example` | Every setting and secret the override needs, as `__SET_ME__` placeholders; copy to `deploy/.env` |
| `deploy.sh` | Without `--apply` a dry run: checks the guards and prints the plan. With `--apply` it builds, tags and pushes (only when `REGISTRY` is set) and deploys through a remote Docker context (only when `DEPLOY_HOST` is set) |

## 1. What runs

```
visitor --HTTPS 443--> Caddy on the host (TLS) --> 127.0.0.1:8080 --> web (nginx: SPA, /api proxy) --> api --> db
```

The same three containers as on a laptop, from `compose.yaml` plus `deploy/compose.prod.yaml`:

- **Ports.** Only `web` publishes a port, on loopback (`MIZAN_WEB_PUBLISH`, default `127.0.0.1:8080`). Caddy on the
  host owns 80 and 443, terminates TLS and forwards to it. `db` and `api` publish nothing.
- **Demo mode.** `APP_AUTH_MODE=demo`: persona logins on sandboxes cloned from the fictional seed, synthetic data only.
  `APP_AI_MODE=mock`: the two AI features replay badged fixtures, no key and no model call. `APP_DEMO_HOSTED=true`
  makes the API refuse a live mode and any upload that is not one of the demo's own files. `MIZAN_COOKIE_SECURE=always`.
- **Guards.** `deploy.sh` refuses an AI mode other than `mock` or `off`, `APP_DEMO_HOSTED` other than `true`, any
  `ANTHROPIC_*` variable in the settings file or the shell, and a build context that fails `scripts/secret-scan.sh`.
- **Limits.** `db` 768 MB and 1 CPU, `api` 1.5 GB and 2 CPUs, `web` 128 MB and half a CPU; restart `unless-stopped`;
  `no-new-privileges`; container logs rotate at 5 x 10 MB.
- **Images.** `mizan-db` (postgres:17-alpine with `db/init` baked in, so a remote Docker context needs no bind mount),
  `mizan-api`, `mizan-web`, named `${MIZAN_IMAGE_PREFIX}mizan-<service>:${MIZAN_IMAGE_TAG}`.
- **Visitor addresses.** nginx trusts `X-Forwarded-For` from Docker's private networks (an inline config in
  `compose.prod.yaml`), see section 4.

## 2. Prerequisites

- **VPS:** 2 vCPU, 4 GB RAM, 40 GB disk, a current Ubuntu LTS or Debian (an assumption: the limits above add up to
  about 2.4 GB). Docker Engine 25 or newer with the Compose plugin 2.24.4 or newer (the override uses `!reset`,
  `!override` and inline `configs`).
- **Domain:** an A record (and AAAA if the VPS has IPv6) for `demo.example.com` pointing to the VPS.
- **Access:** a non-root user with an SSH key, in the `docker` group (that group is root-equivalent: keep the key safe).
  Connect once with `ssh deploy@demo.example.com` so the host key is known: Docker's SSH transport cannot answer the
  prompt.
- **Firewall:** allow 22, 80 and 443 only, for example
  `sudo ufw allow OpenSSH && sudo ufw allow 80/tcp && sudo ufw allow 443/tcp && sudo ufw enable`. Docker-published
  ports bypass ufw, which is one more reason `web` publishes on loopback only.
- **Workstation:** Docker with Compose 2.24.4 or newer, an `ssh` client, a clone of this repository.
- **Registry (recommended):** any OCI registry. Without one, the VPS builds the images itself (slow, and the Maven and
  npm builds need memory the running demo also wants).

## 3. Deploy

1. **Settings and secrets.** `cp deploy/.env.example deploy/.env`, replace every `__SET_ME__` (the file shows how to
   generate each value) and make it readable only by you. `deploy/.env` is ignored by git; never commit it.
   Check the settings with `bash deploy/deploy.sh --dry-run`: it runs the guards and calls no Docker.
2. **Build and push.** Run the gate and `scripts/proof-artifacts.sh` first, so the web image carries this build's
   `proof.json`. Log in to the registry (`docker login registry.example.com`), then

   ```bash
   REGISTRY=registry.example.com/your-namespace bash deploy/deploy.sh --apply
   ```

   The tag is the commit's short hash (with `-dirty-<time>` when the working tree has uncommitted changes), or
   `IMAGE_TAG=...`.
3. **Deploy.**

   ```bash
   REGISTRY=registry.example.com/your-namespace DEPLOY_HOST=deploy@demo.example.com bash deploy/deploy.sh --apply
   ```

   This creates the Docker context `mizan-vps` (`ssh://deploy@demo.example.com`) when it is missing, pulls the images
   on the VPS (the Docker client sends the workstation's registry login with each pull) and runs `up -d --no-build
   --remove-orphans`. Without `REGISTRY` it runs `up -d --build` and the VPS builds. It never runs `down` and never
   removes a volume.
4. **First start.** The api builds the seed template and warms the sandbox pool before readiness turns `UP`, which can
   take several minutes; `web` starts once the api is healthy (the override allows a 15-minute start period). Until
   then Caddy answers 502. Follow it with `docker --context mizan-vps compose -p mizan logs -f api`.

Updating is the same command with a new tag. Take a backup first (section 6): Flyway migrates forward when the api
starts, so going back to an older tag after a migration means restoring that backup. The api is down while it
restarts; there is a single instance of everything.

## 4. TLS with a reverse proxy

Caddy runs on the host, outside compose, so certificates and ports 80 and 443 do not depend on the stack's lifecycle.
Install it from its official package repository, then `/etc/caddy/Caddyfile`:

```
demo.example.com {
    reverse_proxy 127.0.0.1:8080
}
```

and `sudo systemctl reload caddy`. Caddy obtains and renews the Let's Encrypt certificate, redirects HTTP to HTTPS,
streams server-sent events without buffering, and sets `X-Forwarded-For` to the visitor's address (it replaces a
client's own header unless `trusted_proxies` is configured; keep it that way).

Why the visitor's address matters: the API limits new sandboxes to 10 per client address per hour. Behind the proxy,
nginx would see Docker's gateway as the peer of every request, so all visitors would share one budget. The inline
config in `compose.prod.yaml` adds `set_real_ip_from 172.16.0.0/12` and `192.168.0.0/16` at nginx's http level, next
to `web/nginx.conf`'s `real_ip_header X-Forwarded-For`; tested with the web image: with it nginx logs the forwarded
address, without it `172.17.0.1`. This is safe only while nothing but the proxy can reach the published port: keep
`MIZAN_WEB_PUBLISH` on loopback.

Two known gaps, both harmless here: nginx still tells the API `X-Forwarded-Proto: http` (its trust list for that
header lives in `web/nginx.conf` and cannot be extended from outside), which only matters for `MIZAN_COOKIE_SECURE=auto`,
and the override sets `always`. Another proxy works too if it replaces `X-Forwarded-For` (nginx:
`proxy_set_header X-Forwarded-For $remote_addr;`) and does not buffer `/api/` responses (`proxy_buffering off;`, a long
`proxy_read_timeout` for the event streams).

## 5. Verify

```bash
curl -s https://demo.example.com/api/meta/ping
curl -s https://demo.example.com/api/meta/ai     # "mode":"mock" (r3.md 3.2)
curl -s https://demo.example.com/api/meta/auth   # {"mode":"demo"} (SPEC 2.6)
docker --context mizan-vps compose -p mizan ps   # three containers, db and api healthy
docker --context mizan-vps compose -p mizan logs --tail=5 web   # visitors' public addresses, not 172.x.0.1
```

Then open the site, open the demo as a persona, reset it once, and sign out. Run the restore drill (section 6) once.

## 6. Backups and the restore drill

The procedure is the one in [`docs/runbook.md`](../docs/runbook.md) (sections 3 to 5); against the VPS:

- **Off-host, from the workstation** (preferred: the copy leaves the VPS by construction):
  `DOCKER_CONTEXT=mizan-vps MIZAN_BACKUP_DIR=~/mizan-vps-backups bash scripts/backup.sh`. It streams a custom-format
  `pg_dump` (run as `mizan_owner` inside the db container) and the role definitions over SSH.
- **Nightly on the VPS:** clone the repository to `/opt/mizan` (only `scripts/` and `compose.yaml` are used) and add a
  cron entry as in the runbook, `MIZAN_BACKUP_DIR=/var/backups/mizan`. Copy those files off the VPS too.
- **Retention:** 14 days (`MIZAN_BACKUP_KEEP_DAYS`), an assumption for a demo.
- **Restore drill:** `DOCKER_CONTEXT=mizan-vps bash scripts/restore-drill.sh` restores the live database into a scratch
  database inside the same db container, checks every ledger invariant, and drops it. It needs free disk for one more
  copy of the database and counts against the db container's memory: run it at a quiet hour.

The demo's data is synthetic and a fresh volume rebuilds it from the seed, so a lost database costs the visitors their
sandboxes, not real records. The backups still run, because they prove the procedure a client would rely on.

## 7. The 24-hour sandbox purge

Every "Open the demo" and "Reset demo" claims a sandbox, a clone of the frozen seed tenant, from a warm pool of 3
(PRODUCT 8.1). On the hosted demo:

- a sandbox nobody has used for 24 hours is deleted (`APP_DEMO_SANDBOX_IDLETTL=24h`);
- at most 20 sandboxes live at once (`APP_DEMO_SANDBOX_MAXCOUNT=20`, sized to the 768 MB database limit, an
  assumption); beyond that the least recently active go first, so on a busy day a quiet visitor can lose theirs before
  24 hours;
- the purge runs a minute after start and then every 10 minutes;
- one client address may create 10 sandboxes per hour (logins without a session and resets).

Visitors should be told on the landing page that sandboxes are temporary and that only synthetic data belongs there.

## 8. Secrets

- `deploy/.env` stays on the workstation (mode 600). Compose reads it there and sends the values to the VPS as the
  containers' environment, which anyone with Docker access on the VPS can read (`docker inspect`).
- **Session key** (`MIZAN_JWT_SECRET`): change it and redeploy; every visitor is signed out.
- **Database passwords:** the roles keep their passwords until changed inside the database. Run
  `alter role mizan_app password '...'` (or `mizan_cloner`, `mizan_owner`, `postgres`) as `postgres` in the db container
  (`docker --context mizan-vps compose -p mizan exec db psql -U postgres -d mizan`), then update `deploy/.env` and
  redeploy.
- **Data key** (`MIZAN_DATA_KEY`): never change it on a running demo. Fields encrypted under the old key would become
  unreadable; rotation needs a re-encryption step the application does not have.
- No secret is ever written to the images, the compose files, the backups' role files (`--no-role-passwords`) or git.

## 9. Honest limits

- **Untested here.** These files have been syntax-checked, and the nginx trust snippet was tested with the web image,
  but no stack has been started from them: agents may not run `docker compose` on the shared machine. Expect the first
  deployment to need small fixes.
- **One VPS.** No high availability, no zero-downtime updates; a restart of the api interrupts the demo for at least a
  minute, longer when the seed template is rebuilt.
- **Backups on the VPS are not backups** until a copy leaves it.
- **Synthetic data only.** Persona logins are open to anyone by design. With `APP_DEMO_HOSTED=true` imports accept only
  the demo's own files (422 `synthetic_files_only`), but free-text fields still take whatever a visitor types. The
  landing page has to say so, and the 24-hour purge limits how long anything stays.
- **Abuse controls** are the per-address sandbox limit and the sandbox cap; there is no CDN, WAF or DDoS protection.
- **No monitoring** beyond container healthchecks and restart policies. Watch `docker stats` and the logs during the
  first weeks, and adjust the limits and the sandbox cap; they are estimates for a 4 GB VPS.
- **AI only replays.** Until the owner records live fixtures, the badge reads "Hand-authored fixture"; an input without
  a fixture gets the offline baseline.
- **`MIZAN_DATA_KEY`** is required by the override although the current code does not read it yet (SPEC 3.1 and 5.3 use
  it for AES-GCM fields), so a later release cannot start on a forgotten key. Its format in `.env.example` (base64 of 32
  bytes) is an assumption to check against that code.
