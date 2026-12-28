package app.mizan.intake;

import java.util.EnumSet;
import java.util.Set;

/**
 * Pipeline state of an uploaded file ({@code v_import_file.state}, PRODUCT 4.1, docs/spec/intake.md section 4.1):
 * {@code UPLOADED -> SCANNED -> TEMPLATE_FOUND | NEEDS_MAPPING -> PARSED -> VERIFIED | UNVERIFIED | REJECTED -> PUBLISHED}.
 * REJECTED and PUBLISHED are final.
 */
public enum ImportFileState {

    /** Stored, SHA-256 known, waiting for the {@code intake.process-file} job. */
    UPLOADED,
    /** Content sniffed and checked (size, zip limits, XXE-safe), layout fingerprint computed. */
    SCANNED,
    /** An ACTIVE template matches the fingerprint. */
    TEMPLATE_FOUND,
    /** No ACTIVE template matches: the file waits for the mapper (and a template activation). */
    NEEDS_MAPPING,
    /** Rows parsed into canonical lines (row errors recorded). */
    PARSED,
    /** The oracle verified the lines (summary totals, bank credit and count, or go-live structure). */
    VERIFIED,
    /** Only the per-row identity holds: publishable after a SPOT_CHECK approval by someone other than the author. */
    UNVERIFIED,
    /** Never publishes: unsafe or unsupported content, parse errors, oracle failure, or a refused approval. */
    REJECTED,
    /** Its statement is published and handed to the consumer of its kind. */
    PUBLISHED;

    /** The states this one may move to. */
    public Set<ImportFileState> next() {
        return switch (this) {
            case UPLOADED -> EnumSet.of(SCANNED, REJECTED);
            case SCANNED -> EnumSet.of(TEMPLATE_FOUND, NEEDS_MAPPING, REJECTED);
            case NEEDS_MAPPING -> EnumSet.of(TEMPLATE_FOUND);
            case TEMPLATE_FOUND -> EnumSet.of(PARSED);
            case PARSED -> EnumSet.of(VERIFIED, UNVERIFIED, REJECTED);
            case VERIFIED, UNVERIFIED -> EnumSet.of(PUBLISHED, REJECTED);
            case REJECTED, PUBLISHED -> EnumSet.noneOf(ImportFileState.class);
        };
    }

    public boolean canMoveTo(ImportFileState target) {
        return next().contains(target);
    }

    public boolean isFinal() {
        return this == REJECTED || this == PUBLISHED;
    }
}
