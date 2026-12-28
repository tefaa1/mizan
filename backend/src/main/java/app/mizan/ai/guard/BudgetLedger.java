package app.mizan.ai.guard;

import app.mizan.ai.AiUseCase;
import app.mizan.ai.ConditionalOnAiEnabled;
import app.mizan.ai.config.AiModuleProperties;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.time.AppClock;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** LIVE spend of the current UTC month against the configured budgets (r3.md 3.8); unpriced calls count at the ceiling. */
@Component
@ConditionalOnAiEnabled
public class BudgetLedger {

    public enum State {
        OK, WARN, EXHAUSTED
    }

    public record Scope(String name, long limitUsdMicros, long spentUsdMicros, State state) {
    }

    public record Snapshot(String month, LocalDate resetsOn, Scope tenant, Map<AiUseCase, Scope> useCases, Scope global,
                           long liveCalls, long replayCalls) {

        /** The worst state of the tenant and global scopes. */
        public State worst() {
            return tenant.state().compareTo(global.state()) >= 0 ? tenant.state() : global.state();
        }

        /** The scope that blocks the use case, or null. */
        public Scope exhausted(AiUseCase useCase) {
            for (Scope scope : new Scope[] {tenant, useCases.get(useCase), global}) {
                if (scope.state() == State.EXHAUSTED) {
                    return scope;
                }
            }
            return null;
        }
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate reads;
    private final AppClock clock;
    private final AiModuleProperties.Budget budget;

    BudgetLedger(JdbcClient jdbc, PlatformTransactionManager transactions, AppClock clock,
            AiModuleProperties properties) {
        this.jdbc = jdbc;
        this.reads = new TransactionTemplate(transactions);
        this.reads.setReadOnly(true);
        this.reads.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
        this.budget = properties.budget();
    }

    /** The month's spend over every entity of the tenant, whatever the session's entity scope. */
    public Snapshot snapshot(UUID tenantId) {
        try {
            return EntityScope.callWithAll(tenantId, () -> reads.execute(status -> read()));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Snapshot read() {
        YearMonth month = YearMonth.from(clock.instant().atZone(ZoneOffset.UTC));
        Timestamp from = Timestamp.from(month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant());
        Timestamp to = Timestamp.from(month.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant());
        Map<AiUseCase, Long> spent = new EnumMap<>(AiUseCase.class);
        long[] calls = new long[2];
        jdbc.sql("""
                        select use_case, mode, count(*) as calls,
                               coalesce(sum(coalesce(budget_usd_micros, cost_usd_micros)), 0) as cost
                        from ai.ai_call where created_at >= :from and created_at < :to group by use_case, mode
                        """)
                .param("from", from).param("to", to)
                .query(rs -> {
                    boolean live = "LIVE".equals(rs.getString("mode"));
                    calls[live ? 0 : 1] += rs.getLong("calls");
                    if (live) {
                        spent.merge(AiUseCase.ofId(rs.getString("use_case")), rs.getLong("cost"), Long::sum);
                    }
                });
        long total = spent.values().stream().mapToLong(Long::longValue).sum();
        long global = jdbc.sql("select ai.live_spend_month_total(:month)").param("month", month.atDay(1))
                .query(Long.class).single();
        Map<AiUseCase, Scope> useCases = new EnumMap<>(AiUseCase.class);
        for (AiUseCase useCase : AiUseCase.values()) {
            useCases.put(useCase, scope("use-case", budget.useCaseUsd(useCase), spent.getOrDefault(useCase, 0L)));
        }
        return new Snapshot(month.toString(), month.plusMonths(1).atDay(1),
                scope("tenant", budget.tenantMonthlyUsd(), total), useCases,
                scope("global", budget.liveGlobalMonthlyUsd(), global), calls[0], calls[1]);
    }

    private Scope scope(String name, BigDecimal limitUsd, long spent) {
        long limit = limitUsd.movePointRight(6).longValueExact();
        long warn = limitUsd.multiply(budget.warnRatio()).movePointRight(6).longValue();
        return new Scope(name, limit, spent, spent >= limit ? State.EXHAUSTED : spent >= warn ? State.WARN : State.OK);
    }
}
