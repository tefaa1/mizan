package app.mizan.banking;

import java.util.Objects;
import java.util.UUID;

/**
 * Payload of {@code BankMatchReversed:{matchGroupId}} (SPEC 4.3): the ledger reverses the journal of
 * {@code BankLineMatched:{matchGroupId}} into an open period.
 *
 * @param matchGroupId the reversed group
 */
public record BankMatchReversed(UUID matchGroupId) {

    public BankMatchReversed {
        Objects.requireNonNull(matchGroupId, "matchGroupId");
    }
}
