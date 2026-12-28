package app.mizan.disputes.web;

/** Digits the evidence pack renders amounts, AWBs and dates with (PRODUCT 4.3 step 3; {@code disputes.claim.digits}). */
public enum EvidenceDigits {

    /** 0123456789 */
    LATIN,

    /** Arabic-Indic digits (U+0660..U+0669). */
    ARABIC_INDIC
}
