# Lane TAX notes (R2a-R2c)

Decisions and deviations of lane TAX. Owned paths: backend `app.mizan.tax` (main and test), `resources/tax/**`,
migrations V120-V129, web `features/tax`.

## ETA mock (R2a T1-T2)

- `MockEtaApi` is an in-process bean that is always active. `EtaMockController` (profile `mocks`, hidden from OpenAPI)
  mirrors it over HTTP at `/mock/eta/connect/token` (placeholder token, no secret), `/mock/eta/api/v1.0/documents/search`
  and `/mock/eta/api/v1.0/documents/{uuid}/raw`.
- Dataset: `classpath*:seed/r2*/eta-*.json`, either an array of raw ETA documents or `{documents: [...]}` (GEN writes
  these files), plus `EtaMockStore.register(...)` for tests. A document has the ETA SDK fields `uuid, submissionUUID,
  longId, internalID, documentType (I|C|D), documentTypeVersion, status (Valid|Invalid|Rejected|Cancelled|Submitted),
  dateTimeIssued, dateTimeReceived, issuer{id,name}, receiver{id,name}, invoiceLines[{description, itemCode, unitType,
  quantity, unitValue{amountEGP, currencySold}, discount{amount}, netTotal, taxableItems[{taxType T1, rate, amount}]}],
  netAmount, taxTotals[{taxType, amount}], references, salesOrderReference`.
- RECEIVED is filtered by `receiver.id = taxpayerId`, SENT by `issuer.id`. A window wider than 30 days answers 400; a
  refusal for rate answers 429 with Retry-After. `failNextWithRateLimit(n)` simulates it.
- Connector: read straight from `public.connector` (kind `ETA_MOCK`, state ACTIVE, `config.entityId`,
  `config.taxpayerId`, `config.syncedThrough{RECEIVED,SENT}`). The Java `ConnectorKind` enum lacks ETA_MOCK and there is
  no config-update API, so the sync does not write back. The start of a window is max(config syncedThrough, latest
  stored received_at) minus 3 days, else today minus 29 days.
- One page per job. A 429 on search re-enqueues the page at now + Retry-After. A 429 on a raw fetch fails the job, which
  is retried and rolled back. Documents are stored once (unique external_uuid); a re-sync only updates the status, and
  sends `payables.evidence-changed` when a bill is linked.
- `Submitted` documents are skipped until the authority validates them. VALID RECEIVED documents enqueue
  `payables.create-draft-bill` with `ReceivedDocumentParsed`. Provider fee invoices (RECEIVED, party kind PROVIDER,
  INVOICE) enqueue `tax.fee-invoice-tieout` for the issue month.
- Tax code by T1 rate: 14 -> EG-VAT-14, 10 -> EG-VAT-10-PRO, 0 or none -> EG-EXEMPT. Amounts are rounded HALF_UP to
  2 decimals. The issue date is `dateTimeIssued` in Africa/Cairo.
- `tax.process-issued-documents` reads the ISSUED_DOCUMENTS statement lines (camelCase or snake_case members) into SENT
  rows with source RECEIPT_CSV.

## Returns (R2b T1-T4)

- The box maps are `EG-VAT-v1` and `EG-WHT-v1` (JSON labels in `resources/tax/boxes/`). N1 = O2 + RC2 - I2 - I3; M1 is
  the INPUT_VAT_PENDING balance and is shown only.
- A KSA entity gets a DRAFT with box map NONE, used only for coverage. A WHT build there answers 409 box_map_missing.
- Lock: watermark = `ledger.fn_entity_seq_high_water`. The snapshot is canonical JSON (keys sorted, compact), always
  rebuilt in Java because jsonb reorders keys, and hashed with SHA-256.
- Lock submits `VatReturnLocked` / `WhtReturnLocked`. The open-item key is `TAX:` / `TAXREF:` / `WHT:{authority}:{period}`
  and the due date is the last day of the next month. When the net is positive, lock enqueues
  `payables.request-tax-payment` (`TaxPaymentRequest`, accountSystemKey VAT_PAYABLE or WHT_DUE).
- Deviation: `LedgerNumbering.numberNow` does not exist and `fn_number_journals` does not set entity_seq yet (LED). Until
  LED fixes that, a journal without entity_seq is excluded from every return.
- Read endpoints run in read-only transactions: the tenant scope is set only at transaction begin.

## Evidence (R2b T5-T6, R2c E5)

- Fee-invoice tie-out: MATCHED when a `FeeInvoiceEvidenced:{entityCode}:{feeinvKey}` business event exists (PENDING or
  POSTED). Otherwise CANDIDATE, MISMATCH or MISSING within the contract tolerance (default 100 minor units). Mismatches
  enqueue `disputes.raise-exceptions` with a Map payload; the tax module may not import disputes.
- Coverage detectors are DWD, RWCD, DWO and AM, with a tolerance of 100. Resolutions live in
  `vat_return.coverage_resolutions` of the period's VAT DRAFT (created on demand).
- KSA: StAX with DTDs and external entities off. Any DOCTYPE answers 400 xml_doctype_forbidden. Nesting is capped at 64
  levels, and the file at 2 MB (413).
- Checks: 21 codes, each with severity INVALID, MISMATCH or WARN. The worst failed severity sets the evidence status.
- Dedupe: the same bytes (sha256) on the entity, or the same QR text on the same bill, answer 200 with duplicateOf.
  INVALID documents request no draft bill.
- Multipart form: part `file`, or fields `billId` and `qrText`. A JSON part `command` is still accepted.

## Contract changes

- Members were added to EvidenceResult (document, qrFields, draftBillRequested), TaxEvidenceView (coverage),
  EInvoiceSyncRequest (direction, from, to), EInvoiceSyncAccepted (direction, fromDate, toDate) and EInvoiceDto
  (receiverName, orderReference, typeCode, invoiceSubtype, qrFields, referencedUuids, statusCheckedAt).
- VatReturnDetail has new members, appended at the end. The web declares these members locally in
  `features/tax/api.ts` until openapi.json and schema.d.ts are regenerated.
