package app.mizan.settlement.internal;

import app.mizan.intake.StatementPublished;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.calendar.BusinessCalendar;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.settlement.ContractVersion;
import app.mizan.settlement.LineRole;
import app.mizan.settlement.SettlementJobs;
import app.mizan.settlement.internal.Model.Line;
import app.mizan.settlement.internal.Model.PredecessorLine;
import app.mizan.settlement.internal.Model.Shipment;
import app.mizan.settlement.internal.Model.Statement;
import app.mizan.settlement.internal.StatementSettler.Inputs;
import app.mizan.settlement.internal.StatementSettler.Result;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code settlement.process-statement} (settlement.md 6): settles a published REMITTANCE or WALLET statement in the
 * job's transaction. Idempotent: a statement with settlement lines is skipped.
 */
@Component
class ProcessStatementHandler implements JobHandler {

    private static final Logger log = LoggerFactory.getLogger(ProcessStatementHandler.class);

    static final String AUDIT_SETTLED = "settlement.statement_settled";
    static final String AUDIT_HELD = "settlement.statement_held";
    static final String AUDIT_WAITING = "settlement.statement_waiting";
    static final String AUDIT_WAIT_EXPIRED = "settlement.delivery_wait_expired";

    /** Job payload member: when the statement first waited for delivery events (ISO instant). */
    static final String WAITING_SINCE = "waitingSince";
    /** How often a waiting statement looks again for its parcels' delivery events. */
    static final Duration DELIVERY_RECHECK = Duration.ofSeconds(30);
    /** How long a statement waits for them before it settles anyway. */
    static final Duration DELIVERY_WAIT = Duration.ofHours(2);

    /** Thrown while a revision's predecessor is still waiting for its own job: the runner retries with backoff. */
    static final class PredecessorPending extends RuntimeException {
        PredecessorPending(UUID statementId, UUID predecessorId) {
            super("Statement " + statementId + " waits for its predecessor " + predecessorId + " to settle");
        }
    }

    private final JsonMapper json;
    private final SettlementStore store;
    private final ProviderContractService contracts;
    private final BusinessCalendar calendar;
    private final SettlementPosting posting;
    private final AuditLog audit;
    private final JobQueue jobs;
    private final ProviderStatements providerStatements;

    ProcessStatementHandler(JsonMapper json, SettlementStore store, ProviderContractService contracts,
            BusinessCalendar calendar, SettlementPosting posting, AuditLog audit, JobQueue jobs, ProviderStatements providerStatements) {
        this.providerStatements = providerStatements;
        this.jobs = jobs;
        this.json = json;
        this.store = store;
        this.contracts = contracts;
        this.calendar = calendar;
        this.posting = posting;
        this.audit = audit;
    }

    @Override
    public String type() {
        return SettlementJobs.PROCESS_STATEMENT;
    }

    @Override
    public void handle(JsonNode payload) {
        Instant waitingSince = null;
        JsonNode body = payload;
        if (payload.hasNonNull(WAITING_SINCE)) {
            waitingSince = Instant.parse(payload.get(WAITING_SINCE).asString());
            ObjectNode copy = (ObjectNode) payload.deepCopy();
            copy.remove(WAITING_SINCE);
            body = copy;
        }
        StatementPublished published = json.treeToValue(body, StatementPublished.class);
        if (!process(published.statementId(), waitingSince)) {
            ObjectNode again = (ObjectNode) body.deepCopy();
            again.put(WAITING_SINCE, (waitingSince != null ? waitingSince : Instant.now()).toString());
            jobs.enqueue(SettlementJobs.PROCESS_STATEMENT, again, Instant.now().plus(DELIVERY_RECHECK));
        }
    }

    /** Settles one statement (also used by tests and by nothing else); false while it waits for delivery events. */
    boolean process(UUID statementId) {
        return process(statementId, null);
    }

    /**
     * Settles one statement. Returns false, and changes nothing, while a matched parcel line with COD waits for its
     * shipment's delivery business event (fix M3, settlement.md D-FIX-M3): the caller checks again after
     * {@link #DELIVERY_RECHECK}. After {@link #DELIVERY_WAIT} the statement settles anyway (the COD of those parcels then
     * overflows to {@code OVERPAY:}, as before), and the audit says so.
     *
     * @param waitingSince when the statement first waited, null on the first attempt
     */
    boolean process(UUID statementId, Instant waitingSince) {
        Optional<Statement> found = store.statement(statementId);
        if (found.isEmpty()) {
            log.warn("Statement {} is not visible (deleted sandbox?); nothing to settle", statementId);
            return true;
        }
        Statement st = found.get();
        store.lockProvider(st.entityId(), st.counterpartyId());
        if (store.lineCount(st.id()) > 0) {
            return true;
        }
        if (!"PUBLISHED".equals(st.state())) {
            log.warn("Statement {} is {}, not PUBLISHED; settlement skips it", st.id(), st.state());
            return true;
        }
        if (providerStatements.handles(st)) {
            providerStatements.process(st);
            return true;
        }
        Statement predecessor = null;
        List<PredecessorLine> predecessorLines = List.of();
        if (st.supersedesStatementId() != null) {
            predecessor = store.statement(st.supersedesStatementId()).orElse(null);
            if (predecessor != null) {
                predecessorLines = store.settledLines(predecessor.id());
                if (predecessorLines.isEmpty() && "PUBLISHED".equals(predecessor.state())) {
                    throw new PredecessorPending(st.id(), predecessor.id());
                }
            }
        }
        String providerCode = store.partyCode(st.counterpartyId()).orElse("UNKNOWN");
        List<Line> lines = store.lines(st.id());
        Result result = StatementSettler.settle(inputs(st, providerCode, lines, predecessorLines));
        Set<UUID> awaiting = store.shipmentsAwaitingDelivery(st.entityId(), result.lines().stream()
                .filter(l -> l.shipment() != null && l.line().role() == LineRole.PARCEL && l.line().codMinor() != 0)
                .map(l -> l.shipment().id()).collect(Collectors.toCollection(LinkedHashSet::new)));
        if (!awaiting.isEmpty()) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("parcels", awaiting.size());
            data.put("shipmentIds", awaiting.stream().limit(50).map(UUID::toString).toList());
            if (waitingSince == null || Instant.now().isBefore(waitingSince.plus(DELIVERY_WAIT))) {
                if (waitingSince == null) {
                    audit.recordForEntity(st.entityId(), AUDIT_WAITING, "statement", st.id().toString(),
                            st.statementKey() + " r" + st.revision() + " waits for the delivery events of "
                                    + awaiting.size() + " parcel(s)", data);
                }
                return false;
            }
            log.warn("Statement {} settles without the delivery events of {} parcel(s): their COD goes to OVERPAY",
                    st.id(), awaiting.size());
            audit.recordForEntity(st.entityId(), AUDIT_WAIT_EXPIRED, "statement", st.id().toString(),
                    st.statementKey() + " r" + st.revision() + " settled without the delivery events of "
                            + awaiting.size() + " parcel(s) after waiting " + DELIVERY_WAIT.toHours() + " h", data);
        }
        if (result.foots()) {
            store.insert(st, "POSTED", result.lines());
            String eventKey = posting.post(st, providerCode,
                    EventAssembler.remittance(st, providerCode, result.lines()),
                    EventAssembler.posted(result.lines()), predecessor, predecessorLines, "PUBLISHED",
                    app.mizan.platform.audit.Actor.SYSTEM, "settled " + result.lines().size() + " lines, "
                            + result.findings().size() + " exceptions");
            posting.raise(st, result.findings());
            audit.recordForEntity(st.entityId(), AUDIT_SETTLED, "statement", st.id().toString(),
                    st.statementKey() + " r" + st.revision() + ": " + result.lines().size() + " lines settled, "
                            + result.findings().size() + " exceptions",
                    settledData(result, eventKey));
        } else {
            store.insert(st, "HELD", result.lines());
            posting.raise(st, result.findings());
            posting.transition(st.id(), "PUBLISHED", "DOES_NOT_FOOT", app.mizan.platform.audit.Actor.SYSTEM,
                    "declared " + result.declaredNetMinor() + ", computed " + result.computedNetMinor());
            Map<String, Object> data = settledData(result, null);
            data.put("declaredMinor", result.declaredNetMinor());
            data.put("computedMinor", result.computedNetMinor());
            audit.recordForEntity(st.entityId(), AUDIT_HELD, "statement", st.id().toString(),
                    st.statementKey() + " r" + st.revision() + " does not foot: declared "
                            + result.declaredNetMinor() + ", computed " + result.computedNetMinor(),
                    data);
        }
        return true;
    }

    Inputs inputs(Statement st, String providerCode, List<Line> lines, List<PredecessorLine> predecessorLines) {
        Set<String> awbs = new LinkedHashSet<>();
        Set<String> digits = new LinkedHashSet<>();
        Set<String> keys = new LinkedHashSet<>();
        for (Line line : lines) {
            if (line.role() != LineRole.PARCEL) {
                continue;
            }
            if (line.awbNormalized() != null) {
                awbs.add(line.awbNormalized());
                keys.add("SHIPMENT:" + line.awbNormalized());
            }
            if (line.awb() != null) {
                keys.add("SHIPMENT:" + line.awb());
            }
            if (line.orderDigits() != null) {
                digits.add(line.orderDigits());
            }
        }
        List<Shipment> shipments = store.shipments(st.entityId(), st.counterpartyId(), awbs, digits);
        List<UUID> ids = shipments.stream().map(Shipment::id).toList();
        Set<String> allAwbs = new LinkedHashSet<>(awbs);
        shipments.forEach(s -> allAwbs.add(s.awbNormalized()));
        List<ContractVersion> versions = contracts.allVersions(st.entityId());
        Map<String, Integer> lags = new HashMap<>();
        for (PredecessorLine p : predecessorLines) {
            if (p.awbNormalized() != null && p.remitLagBd() != null) {
                lags.putIfAbsent(p.awbNormalized(), p.remitLagBd());
            }
        }
        return new Inputs(st, providerCode, SettlementStore.isAggregator(versions, st.counterpartyId()), lines,
                shipments, store.codChanges(ids), store.shipmentLines(ids), store.openItemKeys(st.entityId(), keys),
                store.providerIdsByCode(), SettlementStore.contracts(versions),
                store.priorLines(st.entityId(), st.counterpartyId(), st.statementKey(), allAwbs),
                store.shipmentsInOtherChains(st.entityId(), st.statementKey(), ids), lags,
                (calendarId, from, to) -> calendarId == null
                        ? calendar.forEntity(st.entityId()).businessDaysBetween(from, to)
                        : calendar.forCalendar(calendarId).businessDaysBetween(from, to));
    }

    private static Map<String, Object> settledData(Result result, String eventKey) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("lineCount", result.lines().size());
        data.put("matched", result.matchedCount());
        data.put("unmatched", result.unmatchedCount());
        data.put("exceptions", result.findings().size());
        data.put("exceptionTypes", new ArrayList<>(result.findings().stream().map(f -> f.type().name())
                .collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new))));
        data.put("netMinor", result.computedNetMinor());
        data.put("eventKey", eventKey);
        return data;
    }
}
