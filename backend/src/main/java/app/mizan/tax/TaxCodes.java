package app.mizan.tax;

import java.util.List;

/**
 * Tax codes of the EG country pack (SPEC 5.2 lists the first four; docs/spec/ledger.md 10.2). Rates are seeded data
 * with a source and a last-verified date, marked "verify per client"; Mizan never files a return.
 */
public final class TaxCodes {

    /** Standard VAT 14 % on sales (OUTPUT). */
    public static final String EG_VAT_14 = "EG-VAT-14";
    /** VAT 10 % on professional services bought (INPUT). */
    public static final String EG_VAT_10_PRO = "EG-VAT-10-PRO";
    /** Exempt supplies (EXEMPT, 0 %). */
    public static final String EG_EXEMPT = "EG-EXEMPT";
    /** Reverse charge 14 % on foreign services (REVERSE_CHARGE). */
    public static final String EG_RC_14 = "EG-RC-14";
    /** Standard VAT 14 % on purchases with evidence (INPUT); addition to SPEC 5.2. */
    public static final String EG_VAT_14_INPUT = "EG-VAT-14-IN";
    /** Standard VAT 14 % on courier fees waiting for the fee invoice (INPUT_PENDING); addition to SPEC 5.2. */
    public static final String EG_VAT_14_PENDING = "EG-VAT-14-PEND";

    /** Every EG code. */
    public static final List<String> EG = List.of(EG_VAT_14, EG_VAT_10_PRO, EG_EXEMPT, EG_RC_14, EG_VAT_14_INPUT,
            EG_VAT_14_PENDING);

    private TaxCodes() {
    }
}
