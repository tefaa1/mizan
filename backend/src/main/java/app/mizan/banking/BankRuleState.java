package app.mizan.banking;

/**
 * Life cycle of a bank rule version ({@code banking.bank_rule.state}): DRAFT -> ACTIVE -> SUPERSEDED (when another
 * version of the code is activated) or RETIRED (R2). At most one ACTIVE version per code.
 */
public enum BankRuleState {
    DRAFT,
    ACTIVE,
    SUPERSEDED,
    RETIRED
}
