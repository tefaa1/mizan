package app.mizan.settlement.internal;

import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.settlement.AccrueExpectedFees;
import app.mizan.settlement.ContractVersion;
import app.mizan.settlement.ExpectedFeesAccrualReversed;
import app.mizan.settlement.ExpectedFeesAccrued;
import app.mizan.settlement.FeeType;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code settlement.accrue-expected-fees} (r2b 4.6, 5, 11.6): prices the provider's delivered parcels (FORWARD, EXCHANGE,
 * CASH_COLLECTION, delivered on or before the period end) whose AWB is on no settlement line of a statement dated on
 * or before the period end, with R1's fee engine and the contract in force on the delivery date, VAT excluded; submits
 * {@code ExpectedFeesAccrued} (period end) and {@code ExpectedFeesAccrualReversed} (next period's first day). Nothing to
 * accrue: no event. Idempotent through the event keys.
 */
@Component
class ExpectedFeeAccrual implements JobHandler {

    static final String TYPE = "settlement.accrue-expected-fees";

    /** One unremitted parcel. */
    record Parcel(String awb, String kind, String status, String returnReason, String zone, String governorate,
            Integer grams, long codMinor, LocalDate deliveredOn) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final ProviderContractService contracts;
    private final BusinessEvents events;
    private final LegalEntities entities;
    private final AuditLog audit;

    ExpectedFeeAccrual(JdbcClient jdbc, JsonMapper json, ProviderContractService contracts, BusinessEvents events,
            LegalEntities entities, AuditLog audit) {
        this.jdbc = jdbc;
        this.json = json;
        this.contracts = contracts;
        this.events = events;
        this.entities = entities;
        this.audit = audit;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    @Transactional
    public void handle(JsonNode payload) {
        accrue(json.treeToValue(payload, AccrueExpectedFees.class));
    }

    /** Returns the accrued total (0 when nothing was accrued). */
    @Transactional
    public long accrue(AccrueExpectedFees job) {
        List<Parcel> parcels = parcels(job.entityId(), job.providerPartyId(), job.periodEnd());
        EnumMap<FeeType, Long> totals = new EnumMap<>(FeeType.class);
        int priced = 0;
        String providerCode = null;
        for (Parcel p : parcels) {
            Optional<ContractVersion> version = contracts.inForce(job.entityId(), job.providerPartyId(),
                    p.deliveredOn());
            if (version.isEmpty()) {
                continue;
            }
            providerCode = version.get().providerCode();
            var terms = version.get().terms();
            String zone = FeeSchedule.zone(terms, p.zone(), p.governorate());
            Map<FeeType, Long> fees = FeeSchedule.expected(terms, terms.aggregatorFeeMinor(), p.kind(), p.status(),
                    p.returnReason(), zone, p.grams(), p.codMinor());
            boolean any = false;
            for (Map.Entry<FeeType, Long> fee : fees.entrySet()) {
                if (fee.getValue() != null && fee.getValue() > 0) {
                    totals.merge(fee.getKey(), fee.getValue(), Long::sum);
                    any = true;
                }
            }
            if (any) {
                priced++;
            }
        }
        long total = totals.values().stream().mapToLong(Long::longValue).sum();
        if (total == 0) {
            return 0;
        }
        String entityCode = entities.find(job.entityId()).orElseThrow().code();
        List<ExpectedFeesAccrued.Line> lines = new ArrayList<>();
        totals.forEach((type, amount) -> lines.add(new ExpectedFeesAccrued.Line(type.name(), amount)));
        String key = entityCode + ":" + providerCode + ":" + job.periodCode();
        String accruedKey = "ExpectedFeesAccrued:" + key;
        events.submit(new BusinessEventDraft(job.entityId(), "ExpectedFeesAccrued", accruedKey, job.periodEnd(),
                "settlement", "fiscal_period", job.periodId(), new ExpectedFeesAccrued(job.providerPartyId(),
                providerCode, job.periodCode(), job.periodEnd(), priced, lines, total)));
        events.submit(new BusinessEventDraft(job.entityId(), "ExpectedFeesAccrualReversed",
                "ExpectedFeesAccrualReversed:" + key, job.nextPeriodStart(), "settlement", "fiscal_period",
                job.periodId(), new ExpectedFeesAccrualReversed(accruedKey, job.nextPeriodStart())));
        audit.recordForEntity(job.entityId(), Actor.system(), "settlement.fees_accrued", "fiscal_period",
                job.periodId().toString(), "Accrued expected fees of " + providerCode + " for " + job.periodCode()
                        + ": " + priced + " parcels, " + total,
                Map.of("providerCode", providerCode, "parcels", priced, "totalMinor", total));
        return total;
    }

    private List<Parcel> parcels(UUID entityId, UUID providerId, LocalDate periodEnd) {
        return jdbc.sql("""
                        select s.awb, s.kind, s.status, s.return_reason, s.zone, s.governorate,
                               s.declared_weight_grams, coalesce(s.final_cod_minor, s.expected_cod_minor, 0) as cod,
                               s.delivered_on
                        from commerce.v_shipment s
                        where s.entity_id = :e and s.provider_party_id = :p
                          and s.kind in ('FORWARD', 'EXCHANGE', 'CASH_COLLECTION')
                          and s.delivered_on is not null and s.delivered_on <= :end
                          and not exists (
                              select 1 from settlement.settlement_line l
                              join intake.v_statement st on st.id = l.statement_id
                              where l.entity_id = s.entity_id and l.awb_normalized = s.awb_normalized
                                and st.statement_date <= :end)
                        order by s.delivered_on, s.awb
                        """)
                .param("e", entityId).param("p", providerId).param("end", periodEnd)
                .query((rs, n) -> new Parcel(rs.getString("awb"), rs.getString("kind"), rs.getString("status"),
                        rs.getString("return_reason"), rs.getString("zone"), rs.getString("governorate"),
                        (Integer) rs.getObject("declared_weight_grams"), rs.getLong("cod"),
                        rs.getObject("delivered_on", LocalDate.class)))
                .list();
    }
}
