# Build lanes: how parallel agents work on Mizan without stepping on each other

Mizan is built by parallel agent lanes (PRODUCT.md 10.6). This file is the protocol every lane follows. The
cross-module contract is `docs/SPEC.md`; behaviour is `docs/PRODUCT.md`.

## 1. Golden rules

1. Work only on the paths your lane owns (section 3). Never edit `pom.xml`, `application.yaml`, platform code,
   another module, the web shell/kit/router, `compose.yaml`, `scripts/`, or `e2e/` unless your lane owns them. If you
   need a shared change, put it under "Needs from integrator" in your report and work around it inside your own module.
2. Backend work happens in **your own copy** of the backend (`.lanes/<lane>/backend`), never in `backend/` directly,
   so your half-written code never breaks another lane's compile. Copy your owned paths back only when they compile
   and your tests pass.
3. Web work happens **in place**, inside your own `web/src/features/<feature>/` folders only.
4. No `git commit`/push. No `docker compose` (the integration phase owns the stack). Never stop, remove or prune
   containers, images or volumes; Testcontainers cleans up its own.
5. Write files with your file tools or bash heredocs, never PowerShell `Set-Content`/`Out-File`. Keep `*.sh` and
   `mvnw` LF. Code, comments and docs in English.
6. No secrets anywhere: no API keys, no real credentials. Dev-only placeholders must say so.
7. Money is `long` minor units + ISO currency; business dates come from `AppClock.today()` / `:today`; business SQL
   never calls `now()`/`current_date`. Every state transition writes an audit event. Errors are problem+json.
8. Cross-module calls follow SPEC 4.1 exactly: `v_*` views, jobs, `BusinessEvents.submit`, platform SPIs. Never inject
   another business module's bean; never read another schema's base table.
9. Public API packages (`app.mizan.<module>` base package) only change additively after the contracts phase.
10. **Every view is `WITH (security_invoker = true)`** and every `fn_*` function is SECURITY INVOKER (SPEC 2.3,
    ADR-013). A plain view runs as the migration owner, which has BYPASSRLS, and would leak every tenant's rows.
    `RowLevelSecurityIT` checks every relation the app role can read.
11. Bind a tenant only through `TenantContext` and the platform's test helpers, never with a raw
    `set_config('app.tenant_id', ...)`: the binding also sets the entity scope and the principal kind, and a session
    without a principal kind sees no entity-owned row.
12. AI is off in R1 and R2 (`app.ai.mode=off`, ADR-014). No AI code before R3; any future AI control in the web app
    carries `data-ai-control`.

## 2. Commands

Paths are relative to the repo root `D:/Freelance/mizan`. Maven always runs with the JDK 25 path:

```bash
export JAVA_HOME="C:/Program Files/Java/jdk-25.0.4.1"
export MAVEN_OPTS="-Xmx768m"
H="bash /d/Freelance/_shared/heavy.sh"         # the machine-wide slot limiter, see below
LANE=ledger                                   # your lane id
mkdir -p .lanes/$LANE/backend
tar --exclude='./target' --exclude='./target-*' -C backend -cf - . | tar -C .lanes/$LANE/backend -xf -
cd .lanes/$LANE/backend
./mvnw -B -q -DskipTests compile              # compile everything in your copy (light: no limiter)
$H ./mvnw -B test -Dtest='app.mizan.ledger.**' -Dsurefire.failIfNoSpecifiedTests=false > target/unit.log 2>&1
$H ./mvnw -B verify -DskipTests=false -Dtest='app.mizan.ledger.**' -Dit.test='app.mizan.ledger.**' \
       -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false > target/it.log 2>&1
```

**The RAM limiter is mandatory.** Sanf, Mizan and Tasyeer build at the same time on one 31 GB machine. Every heavy
command runs through `bash /d/Freelance/_shared/heavy.sh <command>`, which waits for one of 5 machine-wide slots.
Heavy means: `mvnw test` or `verify`, anything that starts Testcontainers or a Spring context, Playwright, and
`docker compose build` or `up` (wrap `bash scripts/demo-gate.sh` as a whole; never nest heavy.sh). Compile-only runs,
tsc, vitest and oxlint do not need it. Environment variables go before `bash` or are exported first
(`heavy.sh JAVA_HOME=... ./mvnw` does not work). Waiting for a slot is normal ("heavy.sh: all 5 slots busy, waiting"):
run long heavy commands with the Bash tool's `run_in_background` option and wait for the completion notification,
instead of a foreground call that times out.

Run at most one Maven process at a time in your lane, and redirect long output to a log file under your copy's
`target/`, then read the tail. ITs start their own Postgres container on a random port; nothing else is needed.

Refresh your copy from `backend/` only for files you do not own (for example after the integrator lands a platform
change): `tar -C backend -cf - src/main/java/app/mizan/platform | tar -C .lanes/$LANE/backend -xf -`.

Copy back when green (from the repo root), for every owned path `P`:

```bash
rm -rf "backend/$P" && mkdir -p "$(dirname "backend/$P")" && cp -r ".lanes/$LANE/backend/$P" "backend/$P"
```

Migrations are single files: copy back only `V<n>__*.sql` files inside your version range.

Web (in place, from `web/`):

```bash
npx tsc --noEmit -p tsconfig.app.json 2>&1 | grep "src/features/<feature>" || echo "no type errors in my feature"
npx vitest run src/features/<feature>
npx oxlint src/features/<feature>
```

Errors in other folders belong to other lanes; ignore them unless they come from your code.

## 3. Ownership

| Lane | Backend packages (main + test) | Migrations | Resources | Web folders |
|---|---|---|---|---|
| platform | `app.mizan.platform`, `app.mizan` root classes, architecture tests | V1-V9, V160-V169 | `application*.yaml`, `db/init`, the `APP_AI_MODE` and `APP_AUTH_MODE` lines of `compose.yaml` | `features/{auth,demo,approvals,settings,users,audit,integrations,jobs}` |
| design | none | none | none | `src/app`, `src/components`, `src/lib`, `src/styles`, `src/pages`, `src/features/landing`, `src/i18n`, `index.html`, `vite.config.ts`, `package.json` |
| ledger | `app.mizan.ledger`, `app.mizan.postingrules`, `app.mizan.tax` | V10-V29 | `ledger/`, `postingrules/`, `tax/` | `features/{golive,ledger,postingrules}` |
| commerce | `app.mizan.commerce` | V30-V39 | `commerce/` | `features/commerce` |
| intake | `app.mizan.intake` | V40-V49 | `intake/` | `features/intake` |
| settlement | `app.mizan.settlement` | V50-V59 | `settlement/` | `features/providers` |
| banking | `app.mizan.banking` | V60-V69 | `banking/` | `features/banking` |
| disputes | `app.mizan.disputes` | V70-V79 | `disputes/` | `features/disputes` |
| reporting | `app.mizan.reporting` | V80-V89 | `reporting/` | `features/{cockpit,reports,exports,proof}`, `public/proof/proof.json` (placeholder) |
| generator / seed | `app.mizan.seed` | V90-V99 | `seed/` | none |

## 4. Report format (your final message)

- What you built (files and packages), with test counts (unit and IT) and the exact commands you ran.
- What is not done or not verified.
- Needs from integrator: shared changes you could not make (pom, platform, shell), each with the reason.
- Contract changes: any additive change to your public API package or views, so dependents know.
