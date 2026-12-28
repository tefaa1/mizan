package app.mizan.tax;

/** What a tax code is used for ({@code tax.tax_code.kind}). */
public enum TaxCodeKind {
    /** VAT charged on sales (Output VAT). */
    OUTPUT,
    /** Recoverable VAT on purchases with evidence (Input VAT). */
    INPUT,
    /** VAT on purchases waiting for the supplier's tax document (Input VAT pending evidence). */
    INPUT_PENDING,
    /** Exempt supplies (rate 0, reported separately). */
    EXEMPT,
    /** Foreign services: the buyer self-assesses output and input VAT. */
    REVERSE_CHARGE
}
