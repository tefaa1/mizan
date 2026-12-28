package app.mizan.ledger.internal;

import app.mizan.platform.money.Currencies;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Currency conversion of journal lines (ADR-002, docs/spec/ledger.md 9.6): the latest SPOT rate on or before the
 * document date, {@code functional = HALF_UP(amount x rate x 10^(digits(functional) - digits(currency)))}. One
 * instance per batch caches the rates it read.
 */
final class FxConverter {

    /** A rate row. */
    record Rate(UUID id, BigDecimal rate) {
    }

    private final JdbcClient jdbc;
    private final UUID tenantId;
    private final Map<String, Optional<Rate>> cache = new HashMap<>();

    FxConverter(JdbcClient jdbc, UUID tenantId) {
        this.jdbc = jdbc;
        this.tenantId = tenantId;
    }

    /** The SPOT rate of {@code currency} in {@code functional} effective on {@code date}. */
    Rate rate(String currency, String functional, LocalDate date) {
        return cache.computeIfAbsent(currency + ">" + functional + "@" + date, k -> jdbc.sql("""
                                select id, rate from ledger.fx_rate
                                where tenant_id = :tenant and base_currency = :currency and quote_currency = :functional
                                  and kind = 'SPOT' and rate_date <= :date
                                order by rate_date desc, created_at desc
                                limit 1
                                """)
                        .param("tenant", tenantId)
                        .param("currency", currency)
                        .param("functional", functional)
                        .param("date", date)
                        .query((rs, n) -> new Rate(rs.getObject("id", UUID.class), rs.getBigDecimal("rate")))
                        .optional())
                .orElseThrow(() -> new PostingException("fx_rate_missing",
                        "no SPOT rate " + currency + "/" + functional + " on or before " + date));
    }

    /** {@code amountMinor} of {@code currency} in minor units of {@code functional} at {@code rate}, HALF_UP. */
    static long convert(long amountMinor, String currency, String functional, BigDecimal rate) {
        int shift = Currencies.minorUnits(functional) - Currencies.minorUnits(currency);
        BigDecimal value = BigDecimal.valueOf(amountMinor).multiply(rate).scaleByPowerOfTen(shift);
        try {
            return value.setScale(0, RoundingMode.HALF_UP).longValueExact();
        } catch (ArithmeticException e) {
            throw new PostingException("amount_overflow", "converted amount overflows");
        }
    }

    /** Splits {@code functional} pro rata to {@code part / whole}, HALF_UP (the remainder goes to the other part). */
    static long proRata(long functional, long part, long whole) {
        if (whole == 0) {
            return 0;
        }
        if (functional == whole) {
            return part;
        }
        return BigDecimal.valueOf(functional).multiply(BigDecimal.valueOf(part))
                .divide(BigDecimal.valueOf(whole), 0, RoundingMode.HALF_UP).longValueExact();
    }
}
