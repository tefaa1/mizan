# Mizan runbook

How to operate Mizan's stack: the demo gate, backups, the restore drill, the proof artifacts, the spikes and CI. The
hosted demo (a VPS, prepared but not deployed) has its own guide: [`deploy/README.md`](../deploy/README.md). Every
script named here lives in `scripts/` and prints a one-line verdict at the end.

## 1. The stack at a glance

| Service | What | Host port | Notes |
|---|---|---|---|
| `db` | Postgres 17 (`postgres:17-alpine`) | `127.0.0.1:5434` | Volume `db-data`; `db/init` creates `mizan_owner` on the first start of an empty volume |
| `api` | Spring Boot (Java 25) | `127.0.0.1:8082` | Migrates as `mizan_owner` in a short-lived JVM, then serves as `mizan_app` (`backend/docker-entrypoint.sh`) |
| `web` | nginx with the SPA | `3002` | Proxies `/api/` only |

Database roles: `postgres` (bootstrap superuser, used only inside the db container), `mizan_owner` (owns the
database and every object, `NOSUPERUSER NOCREATEDB CREATEROLE BYPASSRLS`), `mizan_app` (the API; Row Level Security
applies), `mizan_cloner` (`NOLOGIN`, the sandbox pool's role).

**Readiness.** `GET /actuator/health/readiness` on the API port stays `DOWN` until the seed template is built and
frozen and the sandbox pool holds a warm sandbox (SPEC 3.5), which can take minutes on a first start. Ask the API
itself (`curl -s http://127.0.0.1:8082/actuator/health/readiness`), not nginx: nginx proxies only `/api/`, and its SPA
fallback answers `http://localhost:3002/actuator/...` with `index.html` and status 200.

Everyday commands (repository root):

```bash
docker compose up --build -d                  # start (the README's one-command run)
docker compose -p mizan ps                    # state and health
docker compose -p mizan logs -f api           # follow the API
curl -s http://127.0.0.1:8082/actuator/health/readiness
```

On the shared development machine, `docker compose build` and `up` are heavy: run them through
`bash /d/Freelance/_shared/heavy.sh ...`, and only ever with `-p mizan` (never stop or prune another project's
containers, images or volumes).

## 2. The demo gate (`scripts/demo-gate.sh`)

The definition of done of a release or milestone. It runs, in order:

1. `docker compose -p mizan down -v --remove-orphans`: Mizan's project only, volumes included (a clean state);
2. `docker compose -p mizan build`, then `up -d db api` with `APP_AI_MODE=off` and `APP_AUTH_MODE=demo` (both
   overridable);
3. waits up to 15 minutes (`READY_TIMEOUT_S`) for readiness on `127.0.0.1:8082`, printing progress every 30 s
   (readiness, container health, last log line), and fails at once if the api container stops;
4. `up -d web` once the api container is healthy (see "Why web starts last");
5. Playwright with `e2e/playwright.config.ts` (which runs `e2e/tests` and `e2e/tours`), project `edge` by default
   (`PW_PROJECT=chromium` in CI);
6. one summary line, for example
   `demo-gate: PASS (stack ready in 4m10s; playwright edge: 12/12 passed, 3 spec files, 1 of 1 tour files; total 9m02s)`.

```bash
bash /d/Freelance/_shared/heavy.sh bash scripts/demo-gate.sh     # local (installed Edge)
PW_PROJECT=chromium bash scripts/demo-gate.sh                    # Playwright's Chromium (CI)
```

Outputs: `e2e/playwright-report/` (HTML), `e2e/artifacts/playwright-report.json` (read by the proof script),
`e2e/test-results/` (traces of failures). The stack stays up afterwards, for inspection and the restore drill.

The gate fails when Playwright fails, when the JSON report is missing, or when `e2e/tours` holds spec files and none of
them ran (a configuration that skips the tours must not look like a pass).

**Why web starts last.** `web` depends on a healthy `api`, and compose gives up on a dependency as soon as its
healthcheck reports `unhealthy`. With the healthcheck in `compose.yaml` (start period 30 s, 40 retries 5 s apart) that
happens after about four minutes of seed building, and a plain `docker compose up` then stops with "dependency failed to
start". The gate avoids it by waiting for readiness itself; `deploy/compose.prod.yaml` sets a 15-minute start period.
If a plain `up` stops that way, run `docker compose -p mizan up -d` again once the api is healthy.

## 3. Backups (`scripts/backup.sh`)

**Approach.** Everything Mizan keeps lives in the `mizan` database (documents included: `document` rows and
deduplicated bytes in `document_blob`), so one logical dump is the whole backup; the Docker volume is not copied.
`scripts/backup.sh` writes, from the running stack:

- `mizan-<UTC time>.dump`: `pg_dump --format=custom` of `mizan`, run inside the db container as `mizan_owner`
  (it owns every object and bypasses RLS, so every tenant is included);
- `mizan-<UTC time>.roles.sql`: `pg_dumpall --roles-only --no-role-passwords`, the role definitions a restore into a
  new cluster needs first (passwords come from the deployment's secrets, never from a backup).

A run checks that the dump is a custom-format archive, renames the files into place only when both succeeded, and only
then deletes backups older than the retention.

```bash
bash scripts/backup.sh                                                     # ~/mizan-backups, keep 14 days
MIZAN_BACKUP_DIR=/var/backups/mizan MIZAN_BACKUP_KEEP_DAYS=30 bash scripts/backup.sh
DOCKER_CONTEXT=mizan-vps MIZAN_BACKUP_DIR=~/mizan-vps-backups bash scripts/backup.sh  # the VPS's database, to this machine
```

**Schedule.** Nightly, on the host that runs the stack (cron or a systemd timer), for example:

```cron
30 2 * * * cd /opt/mizan && MIZAN_BACKUP_DIR=/var/backups/mizan bash scripts/backup.sh >> /var/log/mizan-backup.log 2>&1
```

**Retention and targets (assumptions, not policies).** 14 daily dumps on the host plus a copy off the host (another
machine through a Docker context as above, or object storage with the operator's tool of choice). That gives a recovery
point of at most 24 hours; the recovery time is the drill's restore time plus an API start. A real client's retention
follows its country pack and its own rules (marked "verify" in the product), not this default.

**Handling.** A dump holds every tenant's data, including encrypted fields; keep `MIZAN_DATA_KEY` apart from the dumps
(whoever holds both can read them), encrypt the off-host copy, and treat both as confidential. The demo's data is
synthetic, but the procedure is the one a client would run.

## 4. Restore drill (`scripts/restore-drill.sh`)

Proves that a backup restores cleanly and that the restored ledger satisfies every invariant (PRODUCT 8.10, SPEC 5.2).
Against the running `mizan` project; it starts and stops no container:

1. `pg_dump --format=custom` of `mizan` inside the db container as `mizan_owner` (the format of `backup.sh`);
2. `create database mizan_drill_<time>_<pid> owner mizan_owner template template0`;
3. `pg_restore --single-transaction --exit-on-error` into it as `mizan_owner`;
4. `select tenant_id, check_id, description, violations from ledger.fn_invariant_report()` as `mizan_owner` in the
   scratch database (every tenant: the owner bypasses RLS), printed as a table;
5. always, through a trap: `drop database ... with (force)` and the dump file removed.

Only steps 2 and 5 use the bootstrap superuser, over the container's local socket: `mizan_owner` is `NOCREATEDB` by
design (`db/init/01-mizan-owner.sql`) and the drill does not weaken that.

```bash
bash scripts/restore-drill.sh            # after scripts/demo-gate.sh, or against any running stack
```

Exit status 0 means the report returned rows and none of them shows a violation. It exits 1, with the reason in the
summary line, when:

- a row reports violations: the source database breaks an invariant. Find the tenant in the table, then check it live
  with `GET /api/invariants` in that tenant's sandbox;
- `ledger.fn_invariant_report()` does not exist: the ledger migrations are missing from the dumped database;
- the report returns no rows: nothing was checked, which is not a pass;
- `pg_dump` or `pg_restore` fails: usually an object the owner does not own or cannot read (ownership drift in a
  migration). The restore runs in one transaction, so nothing half-restored is left.

CI runs the drill after the gate, on the stack the tours just used. A drill killed hard (for example `kill -9`) can
leave a scratch database; the next run lists it, and it is dropped by hand:

```bash
docker compose -p mizan exec -T db psql -U postgres -d postgres -c 'drop database "mizan_drill_<...>" with (force)'
```

## 5. Restoring a backup for real

Into the running stack's cluster (same roles):

```bash
docker compose -p mizan stop api web
docker compose -p mizan exec -T db psql -U postgres -d postgres -c 'drop database mizan with (force)'
docker compose -p mizan exec -T db psql -U postgres -d postgres \
  -c 'create database mizan owner mizan_owner template template0'
docker compose -p mizan exec -T db psql -U postgres -d mizan -c 'grant connect on database mizan to mizan_app, mizan_cloner'
docker compose -p mizan exec -T db pg_restore -U mizan_owner -d mizan --single-transaction --exit-on-error \
  < ~/mizan-backups/mizan-<UTC time>.dump
docker compose -p mizan up -d          # the entrypoint applies only migrations newer than the dump
bash scripts/restore-drill.sh
```

The explicit `grant connect` repeats what migrations V1 and V6 granted: database-level grants are not part of a
`pg_dump`.

Into a new cluster (a new volume or a new host): start only `db` on the empty volume (`db/init` creates
`mizan_owner` and an empty `mizan`), replay `mizan-<UTC time>.roles.sql` as `postgres`
(`docker compose -p mizan exec -T db psql -U postgres -d postgres < ~/mizan-backups/mizan-<UTC time>.roles.sql`;
errors saying a role already exists are expected), set the login roles' passwords to the deployment's values (the
roles file carries none): `alter role mizan_app password '...'` (`MIZAN_APP_DB_PASSWORD`) and
`alter role mizan_cloner password '...'` (`MIZAN_CLONER_DB_PASSWORD`), then follow the steps above from
`drop database`.

## 6. Proof artifacts (`scripts/proof-artifacts.sh`)

`web/public/proof/proof.json` is the Proof page's only data (SPEC 8.1) and only this script writes it. Order:

1. `./mvnw -B clean verify` in `backend/` (clean, so old `TEST-*.xml` files cannot inflate the counts): Surefire and
   Failsafe reports, `target/artifacts/rls-coverage.json`, `target/artifacts/invariants-seed.json`;
2. `bash scripts/spikes.sh`: `target/artifacts/spike-*.json`;
3. `bash scripts/demo-gate.sh`: `e2e/artifacts/playwright-report.json`;
4. `bash scripts/proof-artifacts.sh`: runs vitest when `web/target/vitest-report.json` is missing, then writes
   `proof.json` with the stamp (commit or "uncommitted", UTC date, OS, CPUs, memory, `java -version` of the JDK 25,
   `node --version`). Commit it with the code it describes.

`--dry-run` prints the JSON instead of writing it; `--strict` exits 1 when any input is missing. A missing input never
becomes a number: its values are `null` and the section carries `"missing": "<what was not found>"`. Beyond SPEC 8.1
the file has a few additive fields (`failed`, `skipped`, `source` on each test count, `flaky` on the tours, `dirty` in
the stamp); `scripts/lib/proof-artifacts.mjs` documents them.

## 7. Day-1 spikes (`scripts/spikes.sh`)

Runs the JUnit tests tagged `spike` (`@Tag("spike")`) with `./mvnw -B verify -Dgroups=spike`, through the RAM limiter
when it exists, logs to `backend/target/spikes.log`, then lists `backend/target/artifacts/spike-*.json` and summarises
each (target, measured, pass or miss). `--backend <dir>` runs it in a lane's copy; extra Maven arguments go after `--`.

Each spike test writes `target/artifacts/spike-<a|b|c|d>-<slug>.json` with at least `id`, `name`, `target`, `measured`,
`unit` and `pass` (plus its stamp). A missed target is written as measured, with `pass: false`; it is never tuned away.
If the default build should skip spikes, the pom excludes the tag in a profile that `-Dgroups` switches off (the
header of `scripts/spikes.sh` shows how), so this script can still select them.

## 8. CI (`.github/workflows/ci.yml`)

On every push and pull request, with no secrets:

| Job | Runs | Fails when |
|---|---|---|
| `backend` | `./mvnw -B verify` on Temurin 25 (Testcontainers on the runner's Docker) | a test fails; the build changes the committed `web/src/api/openapi.json` |
| `web` | `npm ci`, `npm run build`, `npm test`, `npx oxlint`, `npm run gen:api` | build, tests or lint fail; the regenerated `web/src/api` differs from the commit |
| `scripts` | `bash -n` and `shellcheck --severity=warning` on `scripts/` and `deploy/`, `node --check` on `scripts/lib/` | a script has a syntax error or a warning |
| `gate` | after `backend` and `web`: `scripts/demo-gate.sh` with `PW_PROJECT=chromium`, then `scripts/restore-drill.sh` | the gate or the drill fails |

Uploaded: backend reports and artifacts, the Playwright report with `e2e/artifacts` and traces, and the compose logs
when the gate job fails.

## 9. Troubleshooting

- **Readiness never turns UP.** Read the API log (`docker compose -p mizan logs api`): the seed build or the sandbox
  pool failed. The gate prints the last 150 lines when it gives up.
- **"dependency failed to start: container mizan-api-1 is unhealthy"** after a plain `docker compose up`: see "Why web
  starts last" in section 2.
- **Git Bash and Docker paths.** Git Bash rewrites arguments that look like POSIX paths before `docker.exe` sees them;
  the scripts set `MSYS_NO_PATHCONV=1` for their Docker calls and pass container scripts on stdin. Do the same when
  typing such commands by hand (`MSYS_NO_PATHCONV=1 docker compose -p mizan exec -T db ...`).
