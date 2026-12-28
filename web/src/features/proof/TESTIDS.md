# Proof test ids (public page `/proof`, SPEC 8.1)

The page renders only `/proof/proof.json` plus, when signed in, the live `GET /api/invariants`. One gauge per check id:
`data-violations` is the live count when the visitor is signed in, else the seed artifact's (`data-seed-violations`,
`data-live-violations` carry each). A value the build could not measure shows "missing" with the script's note and
gets no data attribute.

| Test id | Element | Tour step |
|---|---|---|
| `proof-page` | `<main>` of the page | 14 |
| `proof-invariant-<checkId>` | invariant gauge, check id kebab-cased (`journals_balance` -> `journals-balance`), `data-violations` | 14 |
| `proof-rls-coverage` | RLS coverage panel, `data-uncovered` (count), `data-covered` | 14 |
| `proof-tests-<suite>` | test-count tile (`backendunit`, `backendintegration`, `webunit`, `tours`), text "<passed> / <total> passed", `data-passed`, `data-total` | 14 |
| `proof-spike-<a|b|c|d>` | day-1 spike tile, `data-pass`; chip `data-state` `PASS` / `MISS` / `MISSING` | (optional) |
| `proof-stamp` | build stamp | (optional) |
| `proof-invariants` | invariant section | (optional) |
| `proof-rls-readable-<kind>` | readable relations per kind | (optional) |
| `proof-no-artifacts` | "No artifacts yet" (placeholder proof.json, `stamp.generated` false) | (optional) |

Note: the tour's `q()` turns `backendUnit` into `backendunit`; this page uses the same rule.

## R3 sections (r3.md 8.1)

Each section shows its artifact file and that artifact's own stamp. Without the artifact it shows "missing"
(`[data-missing]`). The page never carries a `data-ai-*` attribute.

| Test id | Element | Tour step |
|---|---|---|
| `proof-tour-matrix`, `proof-tour-<tour>-<mode>` | tours per AI mode, one row each | M4 |
| `proof-benchmarks` | benchmark table, `data-quiet` | M4 |
| `proof-benchmark-<id>` | one benchmark; `data-pass` only for a quiet run on the target's data set | (optional) |
| `proof-rush` | rush section, `data-state` `NONE` / `RUNNING` / `COMPLETED` / `FAILED` | M4 |
| `proof-rush-start` | "Run the rush" (signed in); disabled while running and after completion | M4 |
| `proof-rush-progress` | live progress while running | M4 |
| `proof-rush-result` | live result; `data-numbering-lag-max`, `data-chainer-lag-max` (seconds), `data-violations` | M4 |
| `proof-rush-artifact` | the bench run's rush summary | (optional) |
| `proof-detectors` | detector metrics, labelled "synthetic, held-out" | M4 |
| `proof-detector-<type>`, `proof-detector-hard-<id>` | one exception type, one hard-class row | M4 |
| `proof-forecast` | forecast accuracy, labelled "simulation" | M4 |
| `proof-ai-evals` | AI evals, `data-status` `no-live-run` / `live` | M4 |
| `proof-ai-eval-<useCase>`, `proof-ai-replay` | one live eval; the replay row, `data-regressions` | (optional) |
| `proof-ai-spend`, `proof-ai-spend-mock-excluded` | live spend; the note that replays "are not billed and are excluded" | M4 |

