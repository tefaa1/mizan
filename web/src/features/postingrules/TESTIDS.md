# Posting rules viewer: test ids (screen 21, `/app/posting-rules`)

No R1 tour step uses this screen.

| Test id | Element |
|---|---|
| `postingrules-rulesets` | the ruleset list |
| `postingrules-ruleset-<code>-v<versionNo>` | one ruleset in the list (URL `?ruleset=<id>`) |
| `postingrules-detail`, `postingrules-state` | the chosen ruleset and its state chip (`data-state` ACTIVE, SUPERSEDED, ...) |
| `postingrules-filter` | filter rules by event or rule id |
| `postingrules-rule-<ruleId>` | one rule: event, condition, line templates |

## Decisions (web lane)
- Read-only: no element changes a ruleset (R2b brings the editor). Expressions are printed in a compact notation:
  `S:SALES` for a system key, `−netMinor` for `neg`, `sum(lines: amountMinor)`, `<openItemKey>` for a key path.
- The rules come from `PostingRulesetDto.rules`; their condition and line templates come from `definition` (format 1),
  read leniently: a rule missing from the definition shows its account list instead.

## R2b: editor (`/app/posting-rules/:id/edit`, P1..P3)
| Test id | Element |
|---|---|
| `rules-new-draft` | on the viewer: new DRAFT from the chosen version (P1; `rules:author`, not OPENING), then opens the editor |
| `rules-edit` | on the viewer for a DRAFT or SIMULATED version: open it in the editor |
| `rules-state` | state chip (`data-state`) |
| `rules-definition` | JSON editor (read-only unless DRAFT/SIMULATED and `rules:author`) |
| `rules-save` | P2 with `If-Match` |
| `rules-period`, `rules-simulate` | period picker, P3 `to: SIMULATED` |
| `rules-diff`, `rules-diff-<accountCode>` | the trial-balance diff (`data-failed` = failed events) and its rows |
| `rules-effective-from`, `rules-reason`, `rules-propose` | P3 `to: PROPOSED` (enabled in SIMULATED with a date and a 5+ character reason) |
