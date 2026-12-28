# Approvals inbox: test ids (screen 3, `/app/approvals`)

| Test id | Element | R1 tour step |
|---|---|---|
| `approvals-row-<requestId>` | the request's table row (desktop) or card (phone); one of the two layouts renders, never both | 2 (go-live approval), 9, 11 |
| `approvals-approve-<requestId>` | one-click Approve (no dialog; `POST /api/approval-requests/{id}/decisions`, `If-Match` = the row's version) | 2, 9, 11 |
| `approvals-reject-<requestId>` | Reject: opens `approvals-reject-dialog` | - |
| `approvals-reject-dialog`, `approvals-reject-dialog-submit` | the reason dialog and its submit button (reason required, up to 2,000 characters) | - |
| `approvals-subject-<requestId>` | link to the subject's screen | - |
| `approvals-table`, `approvals-cards` | the desktop table / the phone list | - |
| `approvals-view-<mine\|pending\|approved\|rejected\|cancelled>` | view switch (URL `?view=`; default `mine` = `mine=true`) | - |
| `approvals-subject-filter` | subject type filter (URL `?subject=`) | - |
| `approvals-count` | request count of the current view | - |
| `approvals-detail`, `approvals-detail-approve`, `approvals-detail-reject` | the request drawer (Enter on a row) and its buttons | - |

Keyboard: on a focused row `a` approves and `r` opens the reject dialog; an `a` that directly follows `g` is the shell's
"g a" go-to sequence and is ignored. Enter opens the drawer.

## Decisions (web lane)
- Approve never asks for confirmation: the tour clicks it and waits for the POST; the decision is reversible only by
  the subject's own flows, so the row shows the summary, amount and level right next to the button instead.
- 412 `stale_version` shows a warning toast and the list refetches; other problems toast their title and detail.
- The list refetches on the SSE topic `approvals` (`approval.requested|level_approved|approved|rejected|cancelled`).
- `testing.tsx` holds the test helpers (render with router, session and QueryClient; fetch mock) used by this lane's
  other features too.
| `stepup-dialog` | the step-up prompt (feature auth) opened when an approval answers 403 `step_up_required`; approving retries after the code is accepted | R2a 9 (bank change) |
