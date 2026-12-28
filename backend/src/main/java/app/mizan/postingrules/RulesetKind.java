package app.mizan.postingrules;

/** Who owns a ruleset version: the country pack (seeded, read-only) or the tenant (R2b editor). */
public enum RulesetKind {
    SYSTEM,
    CUSTOM
}
