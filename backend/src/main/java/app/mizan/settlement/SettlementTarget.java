package app.mizan.settlement;

import java.util.UUID;

/**
 * R2a addition to RemittanceVerified (OWN_RIDERS): where the cash went; null from R1 producers.
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record SettlementTarget(
        String kind,
        UUID moneyAccountId,
        UUID ledgerAccountId,
        String receiptNumber) {
}
