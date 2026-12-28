package app.mizan.intake.internal.template;

/**
 * How dates written as text or plain numbers are read. XLSX cells with a date style are always read as dates (with the
 * workbook's 1900 or 1904 date system), whatever this says. Text dates accept {@code /}, {@code -} or {@code .} as
 * separators, one- or two-digit day and month, and a four-digit year (a two-digit year means 20yy); Arabic-Indic digits
 * are canonicalized first.
 */
public enum DateFormat {
    /** Year, month, day: {@code 2026-10-31}, {@code 2026/10/31}. */
    YMD,
    /** Day, month, year: {@code 31/10/2026}. */
    DMY,
    /** Month, day, year: {@code 10/31/2026}. */
    MDY,
    /** A number (cell or text) counting days in Excel's 1900 date system (serial 1 = 1900-01-01, with Excel's leap-day bug). */
    EXCEL_SERIAL_1900,
    /** A number counting days in Excel's 1904 date system (serial 0 = 1904-01-01). */
    EXCEL_SERIAL_1904
}
