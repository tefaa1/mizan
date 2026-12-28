package app.mizan.ledger.internal;

import app.mizan.ledger.FxRates;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link FxRates}. */
@Service
class JdbcFxRates implements FxRates {

    private final JdbcClient jdbc;
    private final AppClock clock;

    JdbcFxRates(JdbcClient jdbc, AppClock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    @Transactional
    public UUID record(LocalDate date, String from, String to, BigDecimal rate, String source, Kind kind) {
        if (rate == null || rate.signum() <= 0 || from == null || from.equals(to) || source == null || source.isBlank()) {
            throw new IllegalArgumentException("a rate needs two currencies, a positive rate and a source");
        }
        UUID tenantId = TenantContext.require();
        jdbc.sql("""
                        insert into ledger.fx_rate (id, tenant_id, base_currency, quote_currency, rate_date, kind, rate,
                                                    source, created_at)
                        values (:id, :tenant, :from, :to, :date, :kind, :rate, :source, :now)
                        on conflict (tenant_id, base_currency, quote_currency, rate_date, kind, source) do nothing
                        """)
                .param("id", Ids.newId()).param("tenant", tenantId).param("from", from).param("to", to)
                .param("date", date).param("kind", kind.name()).param("rate", rate).param("source", source)
                .param("now", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)).update();
        return jdbc.sql("""
                        select id from ledger.fx_rate
                        where tenant_id = :tenant and base_currency = :from and quote_currency = :to
                          and rate_date = :date and kind = :kind and source = :source
                        """).param("tenant", tenantId).param("from", from).param("to", to).param("date", date)
                .param("kind", kind.name()).param("source", source).query(UUID.class).single();
    }
}
