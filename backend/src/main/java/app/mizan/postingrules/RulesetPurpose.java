package app.mizan.postingrules;

/** What a ruleset posts: business events, or only the go-live journal. One ACTIVE version per entity and purpose. */
public enum RulesetPurpose {
    /** Every business event except GoLiveApproved. */
    STANDARD,
    /** GoLiveApproved only: system-only, never edited (PRODUCT 3 module 2). */
    OPENING
}
