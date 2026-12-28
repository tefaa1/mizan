# ADR-010: Documents in Postgres, bytes deduplicated by SHA-256

- Status: accepted (R1)

## Context
Statements, evidence packs, emails, exports and (R2) receipts and payment files are documents. The infrastructure
budget is `db + api + web` only, so there is no object store, and every sandbox clone would otherwise copy the seed's
files.

## Decision
- `document` rows (tenant-scoped, RLS, optional entity) hold metadata, subject links and the SHA-256 of the bytes.
- `document_blob(sha256 primary key, bytes)` holds each distinct content once. It is the **one table without
  `tenant_id` and RLS**: the app role has no privileges on it at all. Bytes are written through
  `platform_put_blob(sha, bytes)` and read through `platform_read_document(document_id)`, SECURITY DEFINER functions
  that only return bytes for a document row visible to the caller's tenant and entity scope.
- 25 MB per document; content sniffing on upload; images re-encoded without metadata (R2a).
- Exports are documents with a unique `subject_key`, which makes them idempotent.

## Consequences
- Cloning a sandbox copies only document rows. A content hash reveals nothing across tenants because reads go through
  the RLS-checked document row.
- A document-store size metric is exported for operations.
