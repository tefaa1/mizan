# Disputes: test ids (screens 14 `/app/exceptions`, 15 `/app/claims/:id`, 16 `/app/claims/:id/evidence`)

## Exceptions (screen 14)

| Test id | Element | R1 tour step |
|---|---|---|
| `exceptions-select-<exceptionId>` | row checkbox (OPEN exceptions; `claims:manage`) | 10 |
| `exceptions-create-claim` | Create claim from the selection (`POST /api/claims`), then navigates to `/app/claims/<id>` | 10 |
| `exceptions-state-<exceptionId>` | StatusChip, `data-state` = exception state (e.g. `WRITE_OFF_REQUESTED`) | 12 |
| `exceptions-table` | the list (DataTable, cursor pages) | - |
| `exceptions-state-view`, `exceptions-view-<key>` | state tabs incl. the expiring-within-5-business-days queue | - |
| `exceptions-type-view`, `exceptions-type-<key>` | type tabs | - |
| `exceptions-expiring-banner`, `exceptions-selection`, `exceptions-claim-invalid` | queue banner, selection summary, mixed-provider warning | - |
| `exceptions-detail`, `exceptions-dismiss`, `exceptions-request-write-off`, `exceptions-reason` | row drawer and its actions | - |

## Claim (screen 15)

| Test id | Element | R1 tour step |
|---|---|---|
| `claim-state` | StatusChip, `data-state` = claim state | 10, 11 |
| `claim-line-claimable-<exceptionId>` | Money of the line's claimed (capped) amount, from `ClaimLineDto.claimedMinor` | 10 |
| `claim-line-decision-<exceptionId>` | StatusChip, `data-state` = NONE / ACCEPTED / REJECTED / PARTIAL | 11 |
| `claim-line-liability-<exceptionId>` | the liability rule applied | - |
| `claim-evidence-pack` | link opening screen 16 in a new tab | 10 |
| `claim-download-csv` | `<a download href=/api/claims/<id>/evidence.csv>` | 10 |
| `claim-digits` | evidence digits (LATIN / ARABIC_INDIC) for submission | - |
| `claim-submit` | Submit to the simulated outbox | 10 |
| `claim-acknowledge`, `claim-acknowledge-reference`, `claim-acknowledge-date`, `claim-acknowledge-confirm` | record acknowledgement | 10 |
| `claim-record-recovery` | opens the recovery drawer | 11 |
| `claim-recovery-drawer`, `claim-recovery-kind` (native select), `claim-recovery-number`, `claim-recovery-date`, `claim-recovery-net`, `claim-recovery-vat`, `claim-recovery-total`, `claim-recovery-submit` | the recovery form | 11 |
| `claim-recovery-preview` (`data-mode` auto/manual/lumpSum/empty), `claim-recovery-line-<id>`, `claim-recovery-share-<id>`, `claim-recovery-allocation-<id>` | allocation preview | - |
| `claim-accept-rejection-<exceptionId>` | Accept rejection (`claims:accept-rejection`) | 11 |
| `claim-rejection-accepted-<exceptionId>` | shown after acceptance | - |
| `claim-stepper`, `claim-lines`, `claim-recoveries`, `claim-recovery-state-<id>`, `claim-total-claimable`, `claim-total-accepted`, `claim-total-recovered`, `claim-total-outstanding`, `claim-side-state` | layout and totals | - |

## Evidence pack (screen 16, print view)

| Test id | Element | R1 tour step |
|---|---|---|
| `evidence-pack` | the document; the kit's `PrintLayout` root carries `data-print-lang` (default `bilingual`) with `lang="ar"` and `lang="en"` passages | 10 |
| `evidence-download-csv`, `evidence-sent-document`, `evidence-claim-number`, `evidence-draft`, `evidence-lines`, `evidence-line-<exceptionId>`, `evidence-total-exposure`, `evidence-total-claimable`, `evidence-terms` | content | - |

## Decisions (web lane)
- Every command on a claim or exception sends `If-Match` with the claim's version (body, else ETag); recoveries also
  send an `Idempotency-Key` kept across retries of the same request.
- The recovery preview mirrors the server: an amount equal to the outstanding accepted total allocates line by line
  (auto); any other amount needs a manual split that adds up and fits each line.
