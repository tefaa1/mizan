package app.mizan.ledger;

import java.util.UUID;

/**
 * Numbers an entity's journals now (r2b 11.1): takes the entity's numbering lock exclusively in the caller's transaction
 * (waiting for in-flight postings, which hold it shared), runs {@code ledger.fn_number_journals} (number and
 * {@code entity_seq}) and audits like the {@code ledger.number-journals} job. Used by the period close and the VAT
 * return lock.
 */
public interface LedgerNumbering {

    /** Numbers every unnumbered journal of the entity; returns how many were numbered. */
    int numberNow(UUID entityId);
}
