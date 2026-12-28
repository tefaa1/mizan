package app.mizan.intake.internal.template;

/** File formats the R1 pipeline reads (sniffed from the content, never from the file name). */
public enum FileFormat {
    /** RFC 4180 CSV, UTF-8 (with or without BOM) or Windows-1256. */
    CSV,
    /** Office Open XML workbook, read with POI's event API in two passes. */
    XLSX,
    /** SWIFT MT940 customer statement (tags only), read by the built-in parser. */
    MT940,
    /** ISO 20022 camt.053 bank-to-customer statement (R2b, docs/spec/r2b.md); the INT lane adds the parser. */
    CAMT053
}
