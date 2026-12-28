package app.mizan.ledger;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** Records exchange rates ({@code ledger.fx_rate}, append-only; r2c 11). One {@code from} unit costs {@code rate} {@code to}. */
public interface FxRates {

    /** Kinds of {@code fx_rate.kind}. */
    enum Kind { SPOT, CLOSING, AVERAGE, DOCUMENT }

    /** Records a SPOT rate; idempotent on (date, from, to, kind, source): returns the stored id. */
    default UUID record(LocalDate date, String from, String to, BigDecimal rate, String source) {
        return record(date, from, to, rate, source, Kind.SPOT);
    }

    UUID record(LocalDate date, String from, String to, BigDecimal rate, String source, Kind kind);
}
