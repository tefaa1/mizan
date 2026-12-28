package app.mizan.ledger.web;

/**
 * One row of {@code ledger.fn_invariant_report()} (SPEC 5.2): {@code check} is the stable check id
 * ({@code journals_balanced_functional}), {@code violations} the number of offending rows (0 = green; null = the check
 * could not run because its source view, {@code commerce.v_shipment} or {@code reporting.v_waterfall_check}, does not
 * exist yet).
 */
public record InvariantCheckDto(String check, String description, Long violations) {
}
