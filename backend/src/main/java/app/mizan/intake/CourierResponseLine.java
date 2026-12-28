package app.mizan.intake;

import java.time.LocalDate;

/**
 * A courier's answer to one claimed AWB (kind COURIER_RESPONSE, PRODUCT 4.3 step 5).
 *
 * @param lineNo       position in the file
 * @param ticket       the courier's claim ticket as printed (e.g. {@code SWC-2026-1187}); {@code reference}
 * @param claimNumber  the merchant's claim number the courier quotes, if printed (narrows disputes' match)
 * @param awb          the claimed AWB
 * @param decision     ACCEPTED, REJECTED or PARTIAL; when the layout has no decision column it is derived from the
 *                     amounts: accepted 0 = REJECTED, accepted = claimed = ACCEPTED, otherwise PARTIAL
 * @param reasonCode   the courier's reason code (e.g. {@code RTS-CONFIRMED}), if any
 * @param currency     ISO 4217 code
 * @param claimedMinor amount the claim asked for, as the courier repeats it
 * @param acceptedMinor amount the courier accepts ({@code amount_minor}); the row identity is
 *                     ACCEPTED: accepted = claimed, REJECTED: accepted = 0, PARTIAL: 0 < accepted < claimed
 * @param responseDate date of the answer ({@code txn_date})
 * @param note         free text, if any
 */
public record CourierResponseLine(
        int lineNo,
        String ticket,
        String claimNumber,
        String awb,
        ResponseDecision decision,
        String reasonCode,
        String currency,
        long claimedMinor,
        long acceptedMinor,
        LocalDate responseDate,
        String note) implements CanonicalLine {

    public CourierResponseLine {
        Lines.requireLineNo(lineNo);
        Lines.requireText(awb, "awb");
        if (decision == null) {
            decision = acceptedMinor == 0 ? ResponseDecision.REJECTED
                    : acceptedMinor == claimedMinor ? ResponseDecision.ACCEPTED : ResponseDecision.PARTIAL;
        }
        Lines.requireCurrency(currency);
        Lines.requireNotNegative(claimedMinor, "claimedMinor");
        Lines.requireNotNegative(acceptedMinor, "acceptedMinor");
    }

    /** Whether decision and amounts agree (tier 3 row identity). */
    public boolean identityHolds() {
        return switch (decision) {
            case ACCEPTED -> acceptedMinor == claimedMinor;
            case REJECTED -> acceptedMinor == 0;
            case PARTIAL -> acceptedMinor > 0 && acceptedMinor < claimedMinor;
        };
    }

    @Override
    public LineType lineType() {
        return LineType.RESPONSE;
    }

    @Override
    public long amountMinor() {
        return acceptedMinor;
    }

    @Override
    public LocalDate txnDate() {
        return responseDate;
    }

    @Override
    public String reference() {
        return ticket;
    }

    @Override
    public String description() {
        return note;
    }
}
