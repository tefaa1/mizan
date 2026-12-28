package app.mizan.tax.internal;

import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.party.Party;
import app.mizan.platform.party.PartyKind;
import app.mizan.platform.time.AppClock;
import app.mizan.tax.FeeInvoiceTieoutRequest;
import app.mizan.tax.ReceivedDocumentParsed;
import app.mizan.tax.ReceivedDocumentStatusChanged;
import app.mizan.tax.SyncEtaDocuments;
import app.mizan.tax.TaxJobs;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code tax.sync-eta} (r2a 5.1, r2b 5, D29): one Search Documents page per execution through {@link EtaRateLimiter},
 * then the raw document of each new uuid; upserts rows; re-enqueues itself with the continuation token; splits windows
 * longer than 30 days. RECEIVED documents of suppliers become draft bills ({@code payables.create-draft-bill}); fee
 * invoices of PROVIDER parties trigger {@code tax.fee-invoice-tieout}; a status change of a linked document triggers
 * {@code payables.evidence-changed}. SENT documents (R2b) are stored with their sales-order reference.
 */
@Component
class EtaSyncHandler implements JobHandler {

    static final int PAGE_SIZE = 20;
    static final int WINDOW_DAYS = 30;

    private final EtaApi eta;
    private final EtaRateLimiter limiter;
    private final EtaConnectors connectors;
    private final EInvoiceRows rows;
    private final JobQueue jobs;
    private final AppClock clock;
    private final AuditLog audit;
    private final JsonMapper json;
    private final JdbcClient jdbc;

    EtaSyncHandler(EtaApi eta, EtaRateLimiter limiter, EtaConnectors connectors, EInvoiceRows rows, JobQueue jobs,
            AppClock clock, AuditLog audit, JsonMapper json, JdbcClient jdbc) {
        this.eta = eta;
        this.limiter = limiter;
        this.connectors = connectors;
        this.rows = rows;
        this.jobs = jobs;
        this.clock = clock;
        this.audit = audit;
        this.json = json;
        this.jdbc = jdbc;
    }

    @Override
    public String type() {
        return TaxJobs.SYNC_ETA;
    }

    @Override
    public void handle(JsonNode payload) {
        SyncEtaDocuments job = json.treeToValue(payload, SyncEtaDocuments.class);
        String direction = job.direction() == null ? "RECEIVED" : job.direction();
        Optional<EtaConnectors.Connector> found = connectors.forEntity(job.entityId());
        if (found.isEmpty()) {
            return; // no ACTIVE ETA connector: nothing to sync
        }
        EtaConnectors.Connector connector = found.get();
        LocalDate to = job.toDate() != null ? job.toDate() : clock.today();
        LocalDate from = job.fromDate() != null ? job.fromDate() : defaultFrom(job.entityId(), direction, connector, to);
        LocalDate windowEnd = from.plusDays(WINDOW_DAYS - 1L).isBefore(to) ? from.plusDays(WINDOW_DAYS - 1L) : to;
        EtaApi.SearchPage page;
        try {
            limiter.acquire(connector.taxpayerId());
            page = eta.search(connector.taxpayerId(), direction, from, windowEnd, PAGE_SIZE, job.continuationToken());
        } catch (EtaApi.EtaException e) {
            if (e.status() == 429) {
                jobs.enqueue(type(), job, clock.instant().plusSeconds(Math.max(1, e.retryAfterSeconds())));
                return;
            }
            throw e;
        }
        Map<String, Party> byTaxId = rows.partiesByTaxId();
        TreeSet<String> feeInvoiceMonths = new TreeSet<>();
        int created = 0;
        for (JsonNode summary : page.result()) {
            String uuid = summary.path("uuid").asString();
            Optional<String> status = EtaDocumentParser.status(summary.path("status").asString(null));
            if (status.isEmpty()) {
                continue; // Submitted: the next sync's overlap reads it again once validated
            }
            Optional<EInvoiceRows.Existing> existing = rows.find(job.entityId(), direction, uuid);
            if (existing.isPresent()) {
                updateStatus(job.entityId(), existing.get(), status.get());
                continue;
            }
            JsonNode raw;
            try {
                limiter.acquire(connector.taxpayerId());
                raw = eta.raw(connector.taxpayerId(), uuid);
            } catch (EtaApi.EtaException e) {
                if (e.status() == 429) {
                    // Nothing after this page's start is lost: the same page is read again later.
                    throw new IllegalStateException("ETA rate limit while reading " + uuid, e);
                }
                throw e;
            }
            EtaDocumentParser.Parsed doc = EtaDocumentParser.parse(raw);
            String counterpartyTaxId = "RECEIVED".equals(direction) ? doc.issuerTaxId() : doc.receiverTaxId();
            Party party = byTaxId.get(EInvoiceRows.taxKey(counterpartyTaxId));
            UUID rawId = rows.storeRaw(job.entityId(), "eta:" + direction.charAt(0) + ":" + uuid, uuid + ".json",
                    "application/json", json.writeValueAsString(raw).getBytes(StandardCharsets.UTF_8));
            Optional<UUID> id = rows.insert(new EInvoiceRows.NewRow(job.entityId(), direction, "EG", "ETA_SYNC",
                    "ETA_JSON", uuid, doc.submissionUuid(), doc.longId(), doc.internalId(), doc.documentType(),
                    doc.typeVersion(), status.get(), doc.issuerTaxId(), doc.issuerName(), doc.receiverTaxId(),
                    doc.receiverName(), party == null ? null : party.id(), doc.issuedOn(), doc.receivedAt(),
                    doc.currency(), doc.netMinor(), doc.vatMinor(), doc.totalMinor(), doc.lines(), doc.document(),
                    doc.referencedUuids(), "SENT".equals(direction) ? doc.salesOrderReference() : null, null, rawId,
                    null, rows.systemUser(), null, null, null, null, null, null, null, null), clock.instant());
            if (id.isEmpty()) {
                continue; // a parallel sync stored it first
            }
            created++;
            if (!"RECEIVED".equals(direction)) {
                continue;
            }
            boolean provider = party != null && party.kind() == PartyKind.PROVIDER;
            if (provider) {
                if ("INVOICE".equals(doc.documentType())) {
                    feeInvoiceMonths.add(doc.issuedOn().toString().substring(0, 7));
                }
            } else if ("VALID".equals(status.get())) {
                jobs.enqueue(TaxJobs.PAYABLES_CREATE_DRAFT_BILL, new ReceivedDocumentParsed(job.entityId(), id.get(),
                        "ETA_JSON", doc.documentType(), status.get(), party == null ? null : party.id(),
                        doc.issuerTaxId(), doc.issuerName(), doc.internalId(), doc.issuedOn(), doc.currency(),
                        doc.document()));
            }
        }
        for (String month : feeInvoiceMonths) {
            jobs.enqueueOnce(TaxJobs.FEE_INVOICE_TIEOUT, "tieout:" + job.entityId() + ":" + month,
                    new FeeInvoiceTieoutRequest(job.entityId(), month));
        }
        if (page.continuationToken() != null) {
            jobs.enqueue(type(), new SyncEtaDocuments(job.entityId(), direction, from, to, page.continuationToken()));
        } else if (windowEnd.isBefore(to)) {
            jobs.enqueue(type(), new SyncEtaDocuments(job.entityId(), direction, windowEnd.plusDays(1), to, null));
        } else {
            audit.record("einvoice.sync_completed", "connector", connector.id().toString(),
                    "ETA " + direction + " documents synced through " + to,
                    Map.of("entityId", job.entityId(), "direction", direction, "syncedThrough", to.toString()));
        }
        if (created > 0) {
            audit.record("einvoice.documents_received", "connector", connector.id().toString(),
                    created + " ETA " + direction + " documents stored",
                    Map.of("entityId", job.entityId(), "direction", direction, "count", created));
        }
    }

    private void updateStatus(UUID entityId, EInvoiceRows.Existing existing, String status) {
        if (status.equals(existing.status())) {
            jdbc.sql("update tax.e_invoice_document set status_checked_at = :now where id = :id")
                    .param("now", java.sql.Timestamp.from(clock.instant())).param("id", existing.id()).update();
            return;
        }
        jdbc.sql("""
                        update tax.e_invoice_document set status = :status, status_checked_at = :now,
                                                          version = version + 1
                        where id = :id
                        """)
                .param("status", status).param("now", java.sql.Timestamp.from(clock.instant()))
                .param("id", existing.id()).update();
        if (existing.billId() != null) {
            jobs.enqueue(TaxJobs.PAYABLES_EVIDENCE_CHANGED, new ReceivedDocumentStatusChanged(entityId, existing.id(),
                    existing.billId(), existing.status(), status, clock.today()));
        }
    }

    /**
     * {@code syncedThrough - 3 days} (late validations), where {@code syncedThrough} is the later of the connector's
     * {@code receivedSyncedThrough}/{@code sentSyncedThrough} and the last stored submission date (the tax module does
     * not write the platform's connector row); 30 days back when neither exists.
     */
    private LocalDate defaultFrom(UUID entityId, String direction, EtaConnectors.Connector connector, LocalDate to) {
        LocalDate configured = connector.syncedThrough(direction);
        LocalDate stored = jdbc.sql("""
                        select max((received_at at time zone 'Africa/Cairo')::date) from tax.e_invoice_document
                        where entity_id = :e and direction = :d and source = 'ETA_SYNC'
                        """)
                .param("e", entityId).param("d", direction).query(LocalDate.class).optional().orElse(null);
        LocalDate through = configured;
        if (stored != null && (through == null || stored.isAfter(through))) {
            through = stored;
        }
        LocalDate from = through == null ? to.minusDays(WINDOW_DAYS - 1L) : through.minusDays(3);
        if (ChronoUnit.DAYS.between(from, to) < 0) {
            from = to;
        }
        return from;
    }
}
