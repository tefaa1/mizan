package app.mizan.ledger.internal;

import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.money.FunctionalAmounts;
import app.mizan.platform.tenancy.TenantContext;
import java.time.LocalDate;
import java.util.OptionalLong;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** {@link FunctionalAmounts} over {@code ledger.fx_rate}, with the ledger's own rate choice and rounding. */
@Component
class JdbcFunctionalAmounts implements FunctionalAmounts {

    private final JdbcClient jdbc;
    private final LegalEntities entities;

    JdbcFunctionalAmounts(JdbcClient jdbc, LegalEntities entities) {
        this.jdbc = jdbc;
        this.entities = entities;
    }

    @Override
    public OptionalLong convert(UUID entityId, long amountMinor, String currency, LocalDate on) {
        String functional = entities.find(entityId).orElseThrow().functionalCurrency();
        if (functional.equals(currency)) {
            return OptionalLong.of(amountMinor);
        }
        try {
            FxConverter.Rate rate = new FxConverter(jdbc, TenantContext.require()).rate(currency, functional, on);
            return OptionalLong.of(FxConverter.convert(amountMinor, currency, functional, rate.rate()));
        } catch (PostingException e) {
            return OptionalLong.empty(); // no rate, or the converted amount overflows
        }
    }
}
