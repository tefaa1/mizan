package app.mizan.banking;

import java.util.Objects;
import java.util.UUID;

/**
 * Payload of {@link BankingJobs#AUTO_MATCH} ({@code {entityId, moneyAccountId}}, SPEC 4.2).
 *
 * @param entityId       the legal entity of the account
 * @param moneyAccountId the account whose UNMATCHED lines are matched
 */
public record AutoMatchJob(UUID entityId, UUID moneyAccountId) {

    public AutoMatchJob {
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(moneyAccountId, "moneyAccountId");
    }

    /** The {@code enqueueOnce} key: one pending run per account. */
    public String dedupeKey() {
        return BankingJobs.AUTO_MATCH + ":" + moneyAccountId;
    }
}
