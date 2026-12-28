# AI evaluation

Golden sets, held-out locks and results of the two optional AI features (docs/spec/r3.md 6).

| Folder | Content |
|---|---|
| `template-draft/items/{dev,heldout}`, `match-suggest/items/{dev,heldout}.jsonl` | the golden sets, written by the seed generator |
| `*/heldout.lock.json` | hashes of the frozen held-out items; a run that finds another hash fails |
| `match-suggest/authored`, `*/recordings` | authored dev answers; live recordings (none yet) |
| `detectors` | held-out lock of the deterministic detectors (no AI) |
| `results` | one append-only file per live run |

- `bash scripts/eval-replay.sh`: no key, no network. Replays stored answers through the real validators. With authored
  fixtures only it tests the validators, **not the model**.
- `EVAL_CONFIRM=yes bash scripts/eval-live.sh --use-case=...`: owner only; calls and bills the live model.

Confidence intervals are Wilson 95 %. The sets are small, so the intervals are wide: read them, not the point values.

## Live results

<!-- eval-results:start -->
No live run yet. No accuracy number is claimed for any model.
<!-- eval-results:end -->
