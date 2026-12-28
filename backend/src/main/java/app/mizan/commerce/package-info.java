/**
 * Commerce sync (PRODUCT module 3, SPEC 5.3): the order-level subledger mirrored from the store and the courier feeds.
 *
 * <p>This base package is the module's public API (Spring Modulith): the enums of the SQL contract
 * ({@code commerce.v_order}, {@code commerce.v_shipment}), the business event payloads commerce submits to the ledger
 * ({@link app.mizan.commerce.CommerceEvent}, SPEC 4.3), the AWB normalisation shared with the SQL function
 * {@code commerce.fn_normalize_awb}, and the two entry points the seed builder drives
 * ({@link app.mizan.commerce.ProductCatalog}, {@link app.mizan.commerce.ReferenceOrderBackfill}). Commerce owns no job
 * type of SPEC 4.2. Everything else (webhook processors, REST controllers, repositories) is internal.
 *
 * <p>Design: {@code docs/spec/commerce.md}. Changes after the contracts phase are additive only.
 */
// SPEC 4.1 (Modulith-verified): the only modules this one may use.
@ApplicationModule(allowedDependencies = {"platform :: *", "ledger", "tax"})
package app.mizan.commerce;

import org.springframework.modulith.ApplicationModule;
