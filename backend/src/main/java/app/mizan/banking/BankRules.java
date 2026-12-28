package app.mizan.banking;

import java.util.List;
import java.util.UUID;

/**
 * Bank rules (banking module API; the seed builder creates and activates the R1 rules through it, the web through
 * {@code POST /api/bank-rules}). Joins the caller's transaction.
 */
public interface BankRules {

    /** Creates a DRAFT version (audited {@code bankrule.created}). */
    BankRuleView createVersion(NewBankRule rule, UUID actorUserId);

    /**
     * Activates a DRAFT version (audited {@code bankrule.activated}); the code's previous ACTIVE version becomes
     * SUPERSEDED, and auto-match is enqueued for the affected accounts so UNMATCHED lines get categorized.
     *
     * @throws app.mizan.platform.web.DomainException 412 {@code stale_version}, 409 {@code bank_rule_not_draft}, 409
     *         {@code category_requires_finance_ops} for SYSTEM_OF_RECORD in a BOOKS entity
     */
    BankRuleView activate(UUID ruleId, int expectedVersion, UUID actorUserId);

    /** Every version of the entity's rules, by code and version. */
    List<BankRuleView> list(UUID entityId);
}
