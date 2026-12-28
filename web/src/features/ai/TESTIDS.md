# AI test ids (screen 43 and the public surface, docs/spec/r3.md 3.12)

`data-ai-admin` marks installation-level UI (nav entry, mode badge, screen 43, settings link); `data-ai-control` marks
tenant controls (`AiControl`). With the global mode off neither exists anywhere; with the workspace switch off no
`data-ai-control` exists.

| Test id | Element |
|---|---|
| `nav-ai` | nav entry (`ai:read`, only while the global mode is on) |
| `ai-mode-badge` | global badge (`data-mode="live|mock"`), landing header and screen 43 |
| `ai-page` | `/app/ai` |
| `ai-tenant-switch` | the workspace switch (admin only; `aria-checked`) |
| `ai-budgets`, `ai-budget-meter` | budgets (`data-state="OK|WARN|EXHAUSTED"`; one replay line in mock) |
| `ai-tab-calls`, `ai-tab-usage` | tabs |
| `ai-usage-table` | the month's calls; a row opens the trace drawer |
| `ai-usage-summary`, `ai-usage-billed` | usage by use case and mode; LIVE spend |
| `ai-badge` | an answer's label (`data-provenance="live|recorded|authored|baseline"`) |
| `ai-budget-notice` | notice under an `AiControl` at WARN or EXHAUSTED |
| `ai-trace-drawer` | the trace of one run |
| `ai-trace-call` | one call's header (`data-outcome`), with `ai-trace-provenance` |
| `ai-trace-event` | one event (`data-kind`; `data-rejected="true"` with `<del>` for rejections) |
| `settings-ai-link` | settings: link to `/app/ai` |
