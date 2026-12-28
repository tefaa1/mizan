# ADR-009: Sandbox cloning

- Status: accepted (R1)

## Context
Every visitor gets a private copy of the seed tenant (about ten thousand rows across modules, plus documents). Cloning
must be fast (<= 10 s), must not weaken the invariants, and must not give request threads a way to read across tenants.

## Decision
1. **Role.** Cloning runs in SECURITY DEFINER functions owned by `mizan_owner` (`platform_clone_tenant`,
   `platform_delete_tenant`). EXECUTE is granted only to `mizan_cloner`, used by the sandbox-pool job through its own
   DataSource and never by request threads; `RequestThreadsCannotCloneIT` proves the app role gets "permission denied".
   Request threads only claim a WARM sandbox (`platform_claim_sandbox`).
2. **Order.** Each module registers its copy SQL in `tenant_clone_step` with an ordinal. The ledger's steps run in this
   order in one transaction: periods inserted OPEN, journals, postings (one `INSERT ... SELECT`, so the statement-level
   balance trigger sees whole journals), open items and period balances, then each period's status restored. No
   trigger is relaxed.
3. **Ids.** Remapped deterministically with `remap_id(old, target) = md5(old || target)::uuid` (Java twin `Ids.remap`),
   so foreign keys stay consistent without a mapping table. (PRODUCT.md mentions UUIDv5; Postgres has no built-in SHA-1
   uuid function and determinism is what matters.)
4. **Documents.** A clone copies `document` rows, not bytes: seed files live once in `document_blob`, keyed by SHA-256
   (ADR-010).
5. **Audit chain (R2).** Hashes will be computed over content without tenant-specific ids, so a clone's copied chain
   still verifies.
The seed template is built once per image through the real services (webhooks, intake, posting), checked with the
invariant queries, frozen, and only then cloned.

## Consequences
- Adding a table means registering its clone step; `TenantCloneIT` compares row counts for every tenant table.
