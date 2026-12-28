package app.mizan.banking.matching;

import java.math.BigInteger;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Contract tolerances and date windows (docs/spec/banking.md 7.2): the tolerance of an amount is
 * {@code max(tolerance_minor, round_half_up(|amount| * tolerance_bp / 10000))} of the party's contract version effective
 * at the date, 0 without a contract; a window reaches {@code max(10, expected_lag_bd + grace_bd)} business days after the
 * item opened.
 */
public final class Tolerances {

    /** Minimum business days after {@code opened_on} a line may arrive (the window end). */
    public static final int MIN_WINDOW_BD = 10;
    /** Business days before {@code opened_on} a line may arrive (the window start). */
    public static final int EARLY_BD = 2;

    private static final Tolerances NONE = new Tolerances(Map.of());

    private final Map<UUID, List<PartyTerms>> byParty;

    private Tolerances(Map<UUID, List<PartyTerms>> byParty) {
        this.byParty = byParty;
    }

    public static Tolerances none() {
        return NONE;
    }

    public static Tolerances of(Collection<PartyTerms> terms) {
        Map<UUID, List<PartyTerms>> byParty = new HashMap<>();
        for (PartyTerms t : terms) {
            byParty.computeIfAbsent(t.partyId(), k -> new ArrayList<>()).add(t);
        }
        byParty.values().forEach(list -> list.sort(Comparator.comparing(PartyTerms::effectiveFrom)
                .thenComparingInt(PartyTerms::version)));
        return new Tolerances(Map.copyOf(byParty));
    }

    /** The contract version of the party effective at the date (the latest one covering it). */
    public Optional<PartyTerms> termsAt(UUID partyId, LocalDate date) {
        if (partyId == null) {
            return Optional.empty();
        }
        List<PartyTerms> versions = byParty.getOrDefault(partyId, List.of());
        PartyTerms found = null;
        for (PartyTerms t : versions) {
            if (t.covers(date)) {
                found = t;
            }
        }
        return Optional.ofNullable(found);
    }

    /** The tolerance of {@code amountMinor} for the party at the date; 0 without a contract. */
    public long tolerance(UUID partyId, LocalDate date, long amountMinor) {
        return termsAt(partyId, date).map(t -> of(t.toleranceMinor(), t.toleranceBp(), amountMinor)).orElse(0L);
    }

    /** Where a tolerance came from, for the evidence. */
    public Map<String, Object> source(UUID partyId, LocalDate date) {
        Map<String, Object> source = new LinkedHashMap<>();
        termsAt(partyId, date).ifPresentOrElse(t -> {
            source.put("contractId", String.valueOf(t.contractId()));
            source.put("contractVersion", t.version());
            source.put("toleranceMinor", t.toleranceMinor());
            source.put("toleranceBp", t.toleranceBp());
        }, () -> source.put("contract", "none"));
        return source;
    }

    /** Business days after {@code opened_on} that close the item's window: max(10, lag + grace). */
    public int windowDays(UUID partyId, LocalDate openedOn) {
        return termsAt(partyId, openedOn).map(t -> Math.max(MIN_WINDOW_BD, t.expectedLagBd() + t.graceBd()))
                .orElse(MIN_WINDOW_BD);
    }

    /** {@code max(minor, round_half_up(|amount| * bp / 10000))}. */
    public static long of(long minor, int bp, long amountMinor) {
        BigInteger scaled = BigInteger.valueOf(amountMinor).abs().multiply(BigInteger.valueOf(bp));
        BigInteger[] qr = scaled.divideAndRemainder(BigInteger.valueOf(10_000));
        long relative = qr[0].longValueExact() + (qr[1].compareTo(BigInteger.valueOf(5_000)) >= 0 ? 1 : 0);
        return Math.max(minor, relative);
    }
}
