package app.mizan.disputes.internal;

import app.mizan.disputes.ClaimState;
import app.mizan.disputes.ExceptionState;
import app.mizan.platform.web.DomainException;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;

/**
 * The legal transitions of the exception and claim state machines (docs/spec/disputes.md sections 6 and 7). Every
 * service command checks its transition here first; anything else is 409 {@code illegal_transition} with
 * {@code from} and {@code to}.
 */
public final class Transitions {

    private static final Map<ExceptionState, EnumSet<ExceptionState>> EXCEPTION = new EnumMap<>(ExceptionState.class);
    private static final Map<ClaimState, EnumSet<ClaimState>> CLAIM = new EnumMap<>(ClaimState.class);

    static {
        for (ExceptionState s : ExceptionState.values()) {
            EXCEPTION.put(s, EnumSet.noneOf(ExceptionState.class));
        }
        EXCEPTION.get(ExceptionState.OPEN).addAll(EnumSet.of(ExceptionState.IN_CLAIM, ExceptionState.DISMISSED,
                ExceptionState.EXPIRED));
        EXCEPTION.get(ExceptionState.IN_CLAIM).addAll(EnumSet.of(ExceptionState.OPEN, ExceptionState.EXPIRED,
                ExceptionState.ACCEPTED, ExceptionState.PARTIAL, ExceptionState.REJECTED));
        EXCEPTION.get(ExceptionState.ACCEPTED).addAll(EnumSet.of(ExceptionState.RECOVERED,
                ExceptionState.WRITE_OFF_REQUESTED));
        EXCEPTION.get(ExceptionState.PARTIAL).addAll(EnumSet.of(ExceptionState.RECOVERED,
                ExceptionState.WRITE_OFF_REQUESTED));
        EXCEPTION.get(ExceptionState.REJECTED).add(ExceptionState.WRITE_OFF_REQUESTED);
        EXCEPTION.get(ExceptionState.EXPIRED).add(ExceptionState.WRITE_OFF_REQUESTED);
        // approved, or back to the prior state when rejected or cancelled
        EXCEPTION.get(ExceptionState.WRITE_OFF_REQUESTED).addAll(EnumSet.of(ExceptionState.WRITTEN_OFF,
                ExceptionState.ACCEPTED, ExceptionState.PARTIAL, ExceptionState.REJECTED, ExceptionState.EXPIRED));

        for (ClaimState s : ClaimState.values()) {
            CLAIM.put(s, EnumSet.noneOf(ClaimState.class));
        }
        CLAIM.get(ClaimState.DRAFT).add(ClaimState.SUBMITTED);
        CLAIM.get(ClaimState.SUBMITTED).addAll(EnumSet.of(ClaimState.ACKNOWLEDGED, ClaimState.ESCALATED));
        CLAIM.get(ClaimState.ACKNOWLEDGED).addAll(EnumSet.of(ClaimState.RESPONDED, ClaimState.ESCALATED));
        CLAIM.get(ClaimState.ESCALATED).addAll(EnumSet.of(ClaimState.ACKNOWLEDGED, ClaimState.RESPONDED));
        CLAIM.get(ClaimState.RESPONDED).addAll(EnumSet.of(ClaimState.NEGOTIATING, ClaimState.SETTLED));
        CLAIM.get(ClaimState.NEGOTIATING).addAll(EnumSet.of(ClaimState.RESPONDED, ClaimState.SETTLED));
        CLAIM.get(ClaimState.SETTLED).add(ClaimState.CLOSED);
        for (ClaimState s : ClaimState.values()) {
            if (s.withdrawable()) {
                CLAIM.get(s).add(ClaimState.WITHDRAWN);
            }
        }
    }

    private Transitions() {
    }

    public static boolean allowed(ExceptionState from, ExceptionState to) {
        return EXCEPTION.get(from).contains(to);
    }

    public static boolean allowed(ClaimState from, ClaimState to) {
        return CLAIM.get(from).contains(to);
    }

    /** The states an exception may move to from {@code from}. */
    public static Set<ExceptionState> next(ExceptionState from) {
        return EnumSet.copyOf(EXCEPTION.get(from));
    }

    /** The states a claim may move to from {@code from}. */
    public static Set<ClaimState> next(ClaimState from) {
        return EnumSet.copyOf(CLAIM.get(from));
    }

    public static void require(ExceptionState from, ExceptionState to) {
        if (!allowed(from, to)) {
            throw illegal(from.name(), to.name(), "The exception cannot move from " + from + " to " + to + ".");
        }
    }

    public static void require(ClaimState from, ClaimState to) {
        if (!allowed(from, to)) {
            throw illegal(from.name(), to.name(), "The claim cannot move from " + from + " to " + to + ".");
        }
    }

    /** 409 {@code illegal_transition} with {@code from} and {@code to}. */
    public static DomainException illegal(String from, String to, String message) {
        return new DomainException("illegal_transition", message, HttpStatus.CONFLICT, Map.of("from", from, "to", to));
    }
}
