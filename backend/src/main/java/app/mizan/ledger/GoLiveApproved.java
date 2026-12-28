package app.mizan.ledger;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Payload of the {@code GoLiveApproved} business event (SPEC 4.3), produced by the ledger when the finance manager
 * approves the go-live. The OPENING ruleset posts every line, offset to {@code OPENING_BALANCE_CLEARING}, as one
 * journal into the entity's OPENING period, which then closes. Key {@code GoLiveApproved:{entityId}}, document date =
 * the OPENING period's end date (the day before {@code cutOverDate}).
 *
 * @param entityId    the entity going live
 * @param cutOverDate first business day Mizan books for the entity
 * @param lines       the approved opening balances, frozen at submission (one per open item, or per account when the
 *                    account has no items)
 */
public record GoLiveApproved(UUID entityId, LocalDate cutOverDate, List<Line> lines) {

    public GoLiveApproved {
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(cutOverDate, "cutOverDate");
        lines = List.copyOf(Objects.requireNonNull(lines, "lines"));
    }

    /**
     * One opening balance.
     *
     * @param accountCode the chart code ({@code 1200})
     * @param openItemKey the open item it opens ({@code SHIPMENT:<awb>}); required on control accounts, else null
     * @param partyId     the counterparty (courier, bank), may be null
     * @param amountMinor signed amount in the functional currency, + = debit
     * @param reference   the source reference (AWB, statement ref, bank account code)
     * @param openedOn    the item's own date (delivery or statement date), kept as the open item's {@code opened_on}
     *                    so aging survives the go-live; null = the journal's document date. Addition to SPEC 4.3.
     */
    public record Line(String accountCode, String openItemKey, UUID partyId, long amountMinor, String reference,
            LocalDate openedOn) {

        public Line {
            Objects.requireNonNull(accountCode, "accountCode");
        }
    }
}
