# AI fixtures

Answers that `app.ai.mode=mock` replays (docs/spec/r3.md 3.4). Path: `<useCase>/<scenarioKey>.<recorded|authored>.json`.

| Provenance | Produced by | Badge |
|---|---|---|
| `recorded` | a live model call, written by `scripts/ai-record.sh` only | "Recorded live answer (date, model)" |
| `authored` | a person; **no model produced it** (`recordedWith` and token usage are null) | "Hand-authored fixture" |
| none found | the deterministic rule of the feature | "Offline baseline" |

There is no recorded fixture yet: the live adapter has never been called. Never relabel an authored file.

- `scenarioKey` = `AiHashes.scenarioKey(...)`; `requestSha256` = `AiHashes.requestSha256(prompt)`; `promptVersion` =
  the prompt's version. A fixture whose hash or version is stale is not replayed: the gateway falls back to the
  baseline and logs a WARN with the current values. The replay tests (`scripts/eval-replay.sh`) fail on a stale one.
- Keep `recorded` and `authored` files side by side: the CI tour pins `APP_AI_MOCK_PREFER=authored`.
- No real person's data and no credential may appear here (`scripts/secret-scan.sh` scans this folder).
