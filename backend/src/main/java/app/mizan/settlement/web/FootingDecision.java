package app.mizan.settlement.web;

/** What the finance manager decides for a statement that does not foot (PRODUCT 4.4, statement side state). */
public enum FootingDecision {

    /**
     * Post the verified lines as they are (the bank credit confirms them); the STATEMENT_DOES_NOT_FOOT exception stays
     * with disputes for the claim. The statement moves DOES_NOT_FOOT -> MATCHED -> POSTED.
     */
    ACCEPT_LINES,

    /** Keep holding until the provider re-issues the statement; the revision supersedes it and posts in full. */
    AWAIT_REISSUE
}
