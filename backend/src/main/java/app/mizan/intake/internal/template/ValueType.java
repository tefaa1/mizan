package app.mizan.intake.internal.template;

/** How a cell's text becomes a value. */
public enum ValueType {
    /** Canonical text ({@code ArabicText.canonicalize}), trimmed; blank = absent. */
    TEXT,
    /** A code: canonical text, then the template's value map for the field (or the enum name itself). */
    CODE,
    /** A date: a date cell, or text in the template's {@link DateFormat}. */
    DATE,
    /** Money: parsed with the template's number format, converted to minor units of the statement currency (exact). */
    AMOUNT,
    /** A plain decimal (weights). */
    DECIMAL,
    /** A whole number (counts). */
    INTEGER
}
