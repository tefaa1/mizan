package app.mizan.ledger.internal;

import app.mizan.ledger.Side;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The open items a posting batch touches (ADR-003, docs/spec/ledger.md 9.7): their locked balances and the deltas the
 * batch adds, walked line by line. Movements are applied per event through {@link #begin()}: an event that fails
 * leaves the book as it was. Pure apart from the initial load.
 */
final class OpenItemBook {

    /** An open item's identity. */
    record ItemKey(UUID accountId, String key) {
    }

    /**
     * The state of an item: its stored balance plus this batch's deltas.
     *
     * @param stored  true when the row exists in the database (an upsert updates it)
     * @param side    the item's fixed side; null while the item has never moved
     */
    record State(ItemKey id, boolean stored, Side side, String currency, long balance, long functionalBalance,
            long deltaBalance, long deltaFunctional, long deltaOriginal, int deltaCount, UUID partyId,
            LocalDate openedOn, LocalDate lastMovementOn) {

        static State absent(ItemKey id) {
            return new State(id, false, null, null, 0, 0, 0, 0, 0, 0, null, null, null);
        }

        boolean touched() {
            return deltaCount > 0;
        }
    }

    /** What the walk decided for one line: the part that stays on the line's key and the part for the overflow. */
    record Split(long keep, long overflow) {
    }

    private final Map<ItemKey, State> states = new HashMap<>();

    /** Adds a loaded item (locked by the caller). */
    void load(ItemKey id, Side side, String currency, long balance, long functionalBalance, UUID partyId) {
        states.put(id, new State(id, true, side, currency, balance, functionalBalance, 0, 0, 0, 0, partyId, null,
                null));
    }

    State state(ItemKey id) {
        return states.getOrDefault(id, State.absent(id));
    }

    /** Starts the movements of one event. */
    Tx begin() {
        return new Tx();
    }

    /** Items with deltas, sorted by (account, key): the upsert rows. */
    List<State> touched() {
        List<State> out = new ArrayList<>(states.values().stream().filter(State::touched).toList());
        out.sort(Comparator.comparing((State s) -> s.id().accountId()).thenComparing(s -> s.id().key()));
        return out;
    }

    /** The movements of one event, applied to the book on {@link #commit()}. */
    final class Tx {

        private final Map<ItemKey, State> scratch = new LinkedHashMap<>();

        State state(ItemKey id) {
            return scratch.getOrDefault(id, OpenItemBook.this.state(id));
        }

        /**
         * Decides how much of a movement of {@code amount} on {@code id} the item takes (9.7, D24): an open item grows
         * on its side and shrinks to zero against it; the excess beyond zero goes to the overflow, or fails without
         * one. An item at zero (or never seen) reopens on its own side (the account's normal side for a new item when
         * the line has an overflow); a movement against that side goes wholly to the overflow, or opens a new item
         * on the movement's side when the item never existed and the line has no overflow.
         */
        Split split(ItemKey id, long amount, boolean hasOverflow, Side accountNormalSide, String failureCode) {
            State s = state(id);
            Side moving = Side.of(amount);
            if (amount == 0) {
                return new Split(0, 0);
            }
            if (s.balance() == 0) {
                Side expected = s.side() != null ? s.side() : (hasOverflow ? accountNormalSide : moving);
                if (moving == expected) {
                    return new Split(amount, 0);
                }
                if (hasOverflow) {
                    return new Split(0, amount);
                }
                throw new PostingException(failureCode, "open item " + id.key() + " is closed on the "
                        + expected + " side; a " + moving + " movement of " + Math.abs(amount) + " would cross zero");
            }
            Side side = Side.of(s.balance());
            if (moving == side || Math.abs(amount) <= Math.abs(s.balance())) {
                return new Split(amount, 0);
            }
            if (!hasOverflow) {
                throw new PostingException(failureCode, "open item " + id.key() + " has " + s.balance()
                        + "; a movement of " + amount + " would cross zero");
            }
            long keep = -s.balance();
            return new Split(keep, Math.addExact(amount, s.balance()));
        }

        /** Applies a movement that {@link #split} allowed. */
        void move(ItemKey id, String currency, long amount, long functional, UUID partyId, LocalDate documentDate,
                LocalDate itemOpenedOn) {
            if (amount == 0 && functional == 0) {
                return;
            }
            State s = state(id);
            if (s.currency() != null && !s.currency().equals(currency)) {
                throw new PostingException("open_item_currency", "open item " + id.key() + " is in " + s.currency()
                        + ", not " + currency);
            }
            Side side = s.side() != null ? s.side() : Side.of(amount);
            long balance = Math.addExact(s.balance(), amount);
            if (balance != 0 && Side.of(balance) != side) {
                throw new PostingException("open_item_would_cross_zero", "open item " + id.key() + " would cross zero");
            }
            long deltaOriginal = amount != 0 && Side.of(amount) == side ? amount : 0;
            LocalDate opened = s.openedOn();
            if (!s.stored() && opened == null) {
                opened = itemOpenedOn != null ? itemOpenedOn : documentDate;
            }
            LocalDate last = s.lastMovementOn() == null || documentDate.isAfter(s.lastMovementOn()) ? documentDate
                    : s.lastMovementOn();
            if (opened != null && opened.isAfter(last)) {
                last = opened;
            }
            scratch.put(id, new State(id, s.stored(), side, Objects.requireNonNullElse(s.currency(), currency),
                    balance, Math.addExact(s.functionalBalance(), functional), Math.addExact(s.deltaBalance(), amount),
                    Math.addExact(s.deltaFunctional(), functional), Math.addExact(s.deltaOriginal(), deltaOriginal),
                    s.deltaCount() + 1, s.partyId() != null ? s.partyId() : partyId, opened, last));
        }

        void commit() {
            states.putAll(scratch);
            scratch.clear();
        }

        Collection<State> pending() {
            return scratch.values();
        }
    }
}
