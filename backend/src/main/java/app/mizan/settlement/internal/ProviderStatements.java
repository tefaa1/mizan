package app.mizan.settlement.internal;

import app.mizan.disputes.DisputesJobs;
import app.mizan.disputes.ExceptionDraft;
import app.mizan.disputes.ExceptionType;
import app.mizan.disputes.RaiseExceptions;
import app.mizan.disputes.StatementRecovery;
import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.settlement.ContractTerms;
import app.mizan.settlement.ContractVersion;
import app.mizan.settlement.MarketplaceStatementVerified;
import app.mizan.settlement.PayoutVerified;
import app.mizan.settlement.ProviderKind;
import app.mizan.settlement.WalletStatementVerified;
import app.mizan.settlement.internal.Model.Statement;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * R2c statement processing (r2c 4.2-4.4, 5.4): platform-wallet (WALLET of a PLATFORM_WALLET provider), gateway payout
 * (PAYOUT) and marketplace (MARKETPLACE) statements. Writes one settlement line per statement line (line kind, refs,
 * open-item key, match method), raises exceptions (FEE_OVERCHARGE, SHORT_COLLECTION, UNKNOWN_SHIPMENT,
 * GATEWAY_FEE_MISMATCH, CHARGEBACK, STATEMENT_GAP), submits the statement's event and moves it PUBLISHED -> MATCHED ->
 * POSTED. A revision (> 1) or a STATEMENT_GAP posts nothing and keeps its lines HELD (4.2, 4.6).
 */
@Component
class ProviderStatements {

    /** One statement line with its canonical payload. */
    record SLine(UUID id, int lineNo, long amountMinor, LocalDate txnDate, String reference, JsonNode p) {

        String text(String member) {
            JsonNode v = p == null ? null : p.get(member);
            return v == null || v.isNull() || v.asString().isBlank() ? null : v.asString().strip();
        }

        long num(String member) {
            return p == null ? 0 : p.path(member).asLong(0);
        }
    }

    /** One settlement line to write. */
    record Row(SLine line, String kind, String role, String method, UUID shipmentId, String awb, String orderNumber,
            String transactionRef, String caseRef, String payoutRef, String sku, Integer qty, Long itemNet,
            Long itemVat, Long cost, String openItemKey, long chargedFees, long chargedVat, List<String> exceptions) {
    }

    /** The outcome of one statement, for tests. */
    record Outcome(String eventType, Object event, List<Row> rows, List<ExceptionDraft> drafts, String status) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final BusinessEvents events;
    private final JobQueue jobs;
    private final ProviderContractService contracts;
    private final SettlementPosting posting;
    private final AuditLog audit;
    private final AppClock clock;

    ProviderStatements(JdbcClient jdbc, JsonMapper json, BusinessEvents events, JobQueue jobs,
            ProviderContractService contracts, SettlementPosting posting, AuditLog audit, AppClock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.events = events;
        this.jobs = jobs;
        this.contracts = contracts;
        this.posting = posting;
        this.audit = audit;
        this.clock = clock;
    }

    /** True when R2c processing applies to the statement. */
    boolean handles(Statement st) {
        if ("PAYOUT".equals(st.kind()) || "MARKETPLACE".equals(st.kind())) {
            return true;
        }
        return "WALLET".equals(st.kind()) && contracts.inForce(st.entityId(), st.counterpartyId(), st.statementDate())
                .map(v -> v.kind() == ProviderKind.PLATFORM_WALLET).orElse(false);
    }

    Outcome process(Statement st) {
        String providerCode = jdbc.sql("select code from party where id = :id").param("id", st.counterpartyId())
                .query(String.class).single();
        ContractVersion contract = contracts.inForce(st.entityId(), st.counterpartyId(), st.statementDate())
                .orElse(null);
        List<SLine> lines = lines(st.id());
        List<Row> rows = new ArrayList<>();
        List<ExceptionDraft> drafts = new ArrayList<>();
        List<StatementRecovery> recoveries = new ArrayList<>();
        Map<String, Object> header = header(st.id());
        Object event;
        String eventType;
        switch (st.kind()) {
            case "WALLET" -> {
                event = wallet(st, providerCode, contract, lines, header, rows, drafts);
                eventType = WalletStatementVerified.EVENT_TYPE;
            }
            case "PAYOUT" -> {
                event = payout(st, providerCode, contract, lines, header, rows, drafts, recoveries);
                eventType = PayoutVerified.EVENT_TYPE;
            }
            default -> {
                event = marketplace(st, providerCode, contract, lines, header, rows, drafts);
                eventType = MarketplaceStatementVerified.EVENT_TYPE;
            }
        }
        boolean gap = drafts.stream().anyMatch(d -> d.type() == ExceptionType.STATEMENT_GAP);
        boolean revision = st.revision() > 1;
        String status = revision || gap ? "HELD" : "POSTED";
        insert(st, contract, rows, status);
        for (int i = 0; i < drafts.size(); i += RaiseExceptions.MAX_DRAFTS) {
            jobs.enqueue(DisputesJobs.RAISE_EXCEPTIONS,
                    new RaiseExceptions(drafts.subList(i, Math.min(drafts.size(), i + RaiseExceptions.MAX_DRAFTS))));
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("kind", st.kind());
        data.put("lines", rows.size());
        data.put("exceptions", drafts.size());
        data.put("status", status);
        if (revision || gap) {
            audit.recordForEntity(st.entityId(), Actor.system(), ProcessStatementHandler.AUDIT_HELD, "statement",
                    st.id().toString(), st.statementKey() + (revision
                            ? " is a revision: nothing posted, a manual journal is needed (r2c 4.6)"
                            : " does not continue the ledger balance: held (STATEMENT_GAP)"), data);
            return new Outcome(eventType, event, rows, drafts, status);
        }
        events.submit(new BusinessEventDraft(st.entityId(), eventType, eventType + ":" + st.id(), st.statementDate(),
                "settlement", "statement", st.id(), event));
        for (StatementRecovery r : recoveries) {
            jobs.enqueue("disputes.record-statement-recovery", r);
        }
        for (Row row : rows) {
            if ("CARRY_FORWARD".equals(row.kind()) && row.openItemKey() != null
                    && row.openItemKey().startsWith("PROVIDER_AP:")) {
                closeCarried(st, row.openItemKey().substring("PROVIDER_AP:".length()));
            }
        }
        posting.transition(st.id(), "PUBLISHED", "MATCHED", "SYSTEM", "settlement lines created");
        posting.transition(st.id(), "MATCHED", "POSTED", "SYSTEM", eventType + " submitted");
        audit.recordForEntity(st.entityId(), Actor.system(), ProcessStatementHandler.AUDIT_SETTLED, "statement",
                st.id().toString(), "Settled " + st.kind() + " statement " + st.statementKey() + ": " + rows.size()
                        + " lines, " + drafts.size() + " exceptions", data);
        return new Outcome(eventType, event, rows, drafts, status);
    }

    // --- WALLET (4.2) ---------------------------------------------------------------------------------------------

    private WalletStatementVerified wallet(Statement st, String code, ContractVersion contract, List<SLine> lines,
            Map<String, Object> header, List<Row> rows, List<ExceptionDraft> drafts) {
        List<WalletStatementVerified.Credit> credits = new ArrayList<>();
        List<WalletStatementVerified.Fee> fees = new ArrayList<>();
        List<WalletStatementVerified.Payout> payouts = new ArrayList<>();
        List<WalletStatementVerified.CarryForward> carried = new ArrayList<>();
        ContractTerms terms = contract == null ? null : contract.terms();
        long tolerance = terms == null || terms.tolerance() == null ? 0 : terms.tolerance().minor();
        int vatBp = terms == null || terms.vatRateBp() == null ? 0 : terms.vatRateBp();
        String month = st.statementDate().toString().substring(0, 7);
        for (SLine l : lines) {
            String type = l.text("lineType") == null ? "ADJUSTMENT" : l.text("lineType");
            List<String> ex = new ArrayList<>();
            switch (type) {
                case "COD_CREDIT" -> {
                    String awb = l.text("awb");
                    Map<String, Object> s = awb == null ? null : shipment(st.entityId(), awb);
                    if (s == null) {
                        ex.add("UNKNOWN_SHIPMENT");
                        drafts.add(draft(st, ExceptionType.UNKNOWN_SHIPMENT, "UNKNOWN_SHIPMENT:" + st.statementKey()
                                + ":" + (awb == null ? "LINE-" + l.lineNo() : awb), null, awb, l, l.amountMinor(),
                                Map.of("awb", String.valueOf(awb))));
                    } else {
                        long cod = ((Number) s.get("final_cod_minor")).longValue();
                        if (l.amountMinor() < cod - tolerance) {
                            ex.add("SHORT_COLLECTION");
                            drafts.add(draft(st, ExceptionType.SHORT_COLLECTION, "SHORT_COLLECTION:" + s.get("awb"),
                                    (UUID) s.get("id"), (String) s.get("awb"), l, cod - l.amountMinor(),
                                    Map.of("expectedMinor", cod, "creditedMinor", l.amountMinor())));
                        }
                    }
                    UUID shipmentId = s == null ? null : (UUID) s.get("id");
                    UUID orderId = s == null ? null : (UUID) s.get("order_id");
                    String shipmentAwb = s == null ? awb : (String) s.get("awb");
                    credits.add(new WalletStatementVerified.Credit(l.id(), "COD_CREDIT", shipmentAwb, shipmentId,
                            orderId, null, l.amountMinor()));
                    rows.add(row(l, "COD_CREDIT", "PARCEL", s == null ? "NONE" : "EXACT_AWB", shipmentId,
                            shipmentAwb, l.text("orderRef"), null, null, null,
                            s == null ? null : "SHIPMENT:" + s.get("awb"), 0, 0, ex));
                }
                case "PAYMENT_CREDIT" -> {
                    String ref = l.text("transactionRef");
                    Map<String, Object> t = ref == null ? null : transaction(st.entityId(), code, ref);
                    if (t == null) {
                        ex.add("UNKNOWN_SHIPMENT");
                        drafts.add(draft(st, ExceptionType.UNKNOWN_SHIPMENT, "UNKNOWN_TRANSACTION:" + code + ":"
                                + ref, null, null, l, l.amountMinor(), Map.of("transactionRef", String.valueOf(ref))));
                    }
                    credits.add(new WalletStatementVerified.Credit(l.id(), "PAYMENT_CREDIT", null, null,
                            t == null ? null : (UUID) t.get("order_id"), ref, l.amountMinor()));
                    rows.add(row(l, "PAYMENT_CREDIT", "OTHER", t == null ? "NONE" : "TRANSACTION_REF", null, null,
                            l.text("orderRef"), ref, null, null, "PSPTX:" + code + ":" + ref, 0, 0, ex));
                }
                case "FEE" -> {
                    String feeType = l.text("feeType") == null ? "OTHER" : l.text("feeType");
                    long net = Math.abs(l.p().has("netMinor") ? l.num("netMinor") : l.amountMinor());
                    long vat = Math.abs(l.num("vatMinor"));
                    String account = switch (feeType) {
                        case "SHIPPING_LABEL" -> "COURIER_FEES_DELIVERY";
                        case "RETURN_LABEL" -> "COURIER_FEES_RETURN";
                        default -> "PLATFORM_FEES";
                    };
                    Long expected = expectedWalletFee(terms, feeType, l, st.entityId());
                    if (expected != null && net - expected > tolerance) {
                        long diff = net - expected;
                        ex.add("FEE_OVERCHARGE");
                        drafts.add(draft(st, ExceptionType.FEE_OVERCHARGE, "FEE_OVERCHARGE:" + st.statementKey() + ":"
                                + l.lineNo(), null, l.text("awb"), l, diff + bp(diff, vatBp),
                                Map.of("feeType", feeType, "chargedMinor", net, "expectedMinor", expected)));
                    }
                    fees.add(new WalletStatementVerified.Fee(l.id(), feeType, account, l.text("awb"), null, net, vat));
                    rows.add(row(l, "FEE", l.text("awb") == null ? "OTHER" : "PARCEL", "NONE", null, null,
                            l.text("orderRef"), null, null, null, "FEEINV:" + code + ":" + month, net, vat, ex));
                }
                case "PAYOUT" -> {
                    String payoutRef = l.text("payoutRef") != null ? l.text("payoutRef") : st.statementRef();
                    payouts.add(new WalletStatementVerified.Payout(l.id(), payoutRef,
                            l.txnDate() != null ? l.txnDate() : st.statementDate(), Math.abs(l.amountMinor())));
                    rows.add(row(l, "PAYOUT", "OTHER", "NONE", null, null, null, null, null, payoutRef,
                            "PAYOUT:" + code + ":" + payoutRef, 0, 0, ex));
                }
                case "CARRY_FORWARD_DEFICIT" -> {
                    String from = l.text("reference") != null ? l.text("reference") : l.reference();
                    carried.add(new WalletStatementVerified.CarryForward(l.id(), from, Math.abs(l.amountMinor())));
                    rows.add(row(l, "CARRY_FORWARD", "OTHER", "STATEMENT_REF", null, null, null, null, null, null,
                            "PROVIDER_AP:" + from, 0, 0, ex));
                }
                default -> rows.add(row(l, "ADJUSTMENT", "ADJUSTMENT", "NONE", null, null, null, null, null, null,
                        null, 0, 0, ex));
            }
        }
        long opening = (Long) header.get("opening");
        long closing = (Long) header.get("closing");
        long book = itemBalance(st.entityId(), "WALLET:" + code);
        if (book != Math.max(opening, 0)) {
            drafts.add(draft(st, ExceptionType.STATEMENT_GAP, "STATEMENT_GAP:" + st.id(), null, null, null,
                    Math.abs(Math.max(opening, 0) - book), Map.of("ledgerMinor", book, "openingMinor", opening)));
        }
        return new WalletStatementVerified(st.id(), st.statementKey(), st.counterpartyId(), code, st.statementDate(),
                (LocalDate) header.get("period_start"), (LocalDate) header.get("period_end"), opening, closing,
                credits, fees, payouts, carried, Math.max(0, -closing));
    }

    private Long expectedWalletFee(ContractTerms terms, String feeType, SLine l, UUID entityId) {
        if (terms == null) {
            return null;
        }
        if ("COD_FEE".equals(feeType) && terms.codFee() != null && terms.codFee().flatMinor() != null) {
            return terms.codFee().flatMinor();
        }
        if ("SHIPPING_LABEL".equals(feeType) && terms.extension("labelRates") instanceof List<?> rates
                && l.text("awb") != null) {
            Map<String, Object> s = shipment(entityId, l.text("awb"));
            if (s == null || s.get("zone") == null) {
                return null;
            }
            String zone = ((String) s.get("zone")).toUpperCase(Locale.ROOT);
            Integer grams = s.get("declared_weight_grams") == null ? null
                    : ((Number) s.get("declared_weight_grams")).intValue();
            for (Object o : rates) {
                if (o instanceof Map<?, ?> r && zone.equals(String.valueOf(r.get("zone")))) {
                    long amount = ((Number) r.get("amountMinor")).longValue();
                    int max = ((Number) r.get("maxGrams")).intValue();
                    long extra = terms.extraKgMinor() == null ? 0 : terms.extraKgMinor();
                    if (grams != null && grams > max) {
                        amount += (long) Math.ceilDiv(grams - max, 1000) * extra;
                    }
                    return amount;
                }
            }
        }
        return null;
    }

    // --- PAYOUT (4.3) ---------------------------------------------------------------------------------------------

    private PayoutVerified payout(Statement st, String code, ContractVersion contract, List<SLine> lines,
            Map<String, Object> header, List<Row> rows, List<ExceptionDraft> drafts,
            List<StatementRecovery> recoveries) {
        List<PayoutVerified.Capture> captures = new ArrayList<>();
        List<PayoutVerified.Refund> refunds = new ArrayList<>();
        List<PayoutVerified.Chargeback> chargebacks = new ArrayList<>();
        List<PayoutVerified.ChargebackReversal> reversals = new ArrayList<>();
        List<PayoutVerified.ChargebackFee> cbFees = new ArrayList<>();
        List<PayoutVerified.FeeRefund> feeRefunds = new ArrayList<>();
        List<WalletStatementVerified.CarryForward> carried = new ArrayList<>();
        ContractTerms terms = contract == null ? null : contract.terms();
        long tolerance = terms == null || terms.tolerance() == null ? 0 : terms.tolerance().minor();
        int vatBp = terms == null || terms.vatRateBp() == null ? 0 : terms.vatRateBp();
        Map<String, Long> cbFeeByCase = new LinkedHashMap<>();
        for (SLine l : lines) {
            if ("CHARGEBACK_FEE".equals(l.text("lineType")) && l.text("caseRef") != null) {
                cbFeeByCase.merge(l.text("caseRef"), Math.abs(l.num("feeMinor")) + Math.abs(l.num("feeVatMinor")),
                        Long::sum);
            }
        }
        for (SLine l : lines) {
            String type = l.text("lineType") == null ? "ADJUSTMENT" : l.text("lineType");
            String ref = l.text("transactionRef");
            String caseRef = l.text("caseRef");
            long gross = Math.abs(l.num("grossMinor"));
            long fee = Math.abs(l.num("feeMinor"));
            long feeVat = Math.abs(l.num("feeVatMinor"));
            List<String> ex = new ArrayList<>();
            Map<String, Object> t = ref == null ? null : transaction(st.entityId(), code, ref);
            UUID orderId = t == null ? null : (UUID) t.get("order_id");
            String method = t == null ? "NONE" : "TRANSACTION_REF";
            switch (type) {
                case "CAPTURE" -> {
                    if (t == null) {
                        ex.add("UNKNOWN_SHIPMENT");
                        drafts.add(draft(st, ExceptionType.UNKNOWN_SHIPMENT, "UNKNOWN_TRANSACTION:" + code + ":" + ref,
                                null, null, l, gross, Map.of("transactionRef", String.valueOf(ref))));
                    }
                    Long expected = bpFlat(terms, "captureFee", gross);
                    if (expected != null && Math.abs(fee - expected) > tolerance) {
                        long diff = Math.abs(fee - expected);
                        ex.add("GATEWAY_FEE_MISMATCH");
                        drafts.add(draft(st, ExceptionType.GATEWAY_FEE_MISMATCH, "GWFEE:" + code + ":" + ref, null,
                                null, l, diff + bp(diff, vatBp), Map.of("transactionRef", String.valueOf(ref),
                                        "chargedMinor", fee, "expectedMinor", expected)));
                    }
                    captures.add(new PayoutVerified.Capture(l.id(), ref, orderId, gross, fee, feeVat));
                    rows.add(row(l, "CAPTURE", "OTHER", method, null, null, l.text("orderRef"), ref, null, null,
                            "PSPTX:" + code + ":" + ref, fee, feeVat, ex));
                }
                case "REFUND" -> {
                    refunds.add(new PayoutVerified.Refund(l.id(), ref, l.text("parentTransactionRef"), orderId, gross,
                            fee, feeVat));
                    rows.add(row(l, "REFUND", "OTHER", method, null, null, l.text("orderRef"), ref, null, null,
                            "PSPTX:" + code + ":" + ref, fee, feeVat, ex));
                }
                case "CHARGEBACK" -> {
                    long amount = gross != 0 ? gross : Math.abs(l.amountMinor());
                    ex.add("CHARGEBACK");
                    drafts.add(draft(st, ExceptionType.CHARGEBACK, "CHARGEBACK:" + code + ":" + caseRef, null, null,
                            l, amount + cbFeeByCase.getOrDefault(caseRef, 0L), Map.of("caseRef",
                                    String.valueOf(caseRef), "transactionRef", String.valueOf(ref))));
                    chargebacks.add(new PayoutVerified.Chargeback(l.id(), caseRef, ref, orderId, amount));
                    rows.add(row(l, "CHARGEBACK", "OTHER", method, null, null, l.text("orderRef"), ref, caseRef, null,
                            "CHARGEBACK:" + code + ":" + caseRef, 0, 0, ex));
                }
                case "CHARGEBACK_REVERSAL" -> {
                    long amount = gross != 0 ? gross : Math.abs(l.amountMinor());
                    reversals.add(new PayoutVerified.ChargebackReversal(l.id(), caseRef, orderId, amount));
                    recoveries.add(new StatementRecovery(st.entityId(), "CHARGEBACK:" + code + ":" + caseRef, st.id(),
                            l.id(), amount, st.currency(), st.statementDate()));
                    rows.add(row(l, "CHARGEBACK_REVERSAL", "OTHER", method, null, null, l.text("orderRef"), ref,
                            caseRef, null, "CHARGEBACK:" + code + ":" + caseRef, 0, 0, ex));
                }
                case "CHARGEBACK_FEE" -> {
                    cbFees.add(new PayoutVerified.ChargebackFee(l.id(), caseRef, orderId, fee, feeVat));
                    rows.add(row(l, "CHARGEBACK_FEE", "OTHER", method, null, null, l.text("orderRef"), ref, caseRef,
                            null, null, fee, feeVat, ex));
                }
                case "CARRY_FORWARD_DEFICIT" -> {
                    String from = l.text("reference") != null ? l.text("reference") : l.reference();
                    carried.add(new WalletStatementVerified.CarryForward(l.id(), from, Math.abs(l.amountMinor())));
                    rows.add(row(l, "CARRY_FORWARD", "OTHER", "STATEMENT_REF", null, null, null, null, null, null,
                            "PROVIDER_AP:" + from, 0, 0, ex));
                }
                default -> {
                    // ADJUSTMENT: a fee refund (a GATEWAY_FEE_MISMATCH recovered on a later payout)
                    String reference = l.text("reference") != null ? l.text("reference") : l.reference();
                    long refundFee = fee != 0 ? fee : Math.abs(l.amountMinor()) - feeVat;
                    feeRefunds.add(new PayoutVerified.FeeRefund(l.id(), reference, refundFee, feeVat));
                    if (reference != null && reference.startsWith("GWFEE:")) {
                        recoveries.add(new StatementRecovery(st.entityId(), reference, st.id(), l.id(),
                                refundFee + feeVat, st.currency(), st.statementDate()));
                    }
                    rows.add(row(l, "ADJUSTMENT", "ADJUSTMENT", "NONE", null, null, null, null, null, null, null,
                            0, 0, ex));
                }
            }
        }
        long net = PayoutVerified.computedNet(captures, refunds, chargebacks, reversals, cbFees, feeRefunds, carried);
        return new PayoutVerified(st.id(), st.statementKey(), st.counterpartyId(), code, st.statementRef(),
                st.statementDate(), header.get("period_end") == null ? st.statementDate()
                        : (LocalDate) header.get("period_end"), net, captures, refunds, chargebacks, reversals,
                cbFees, feeRefunds, carried);
    }

    // --- MARKETPLACE (4.4) ----------------------------------------------------------------------------------------

    private MarketplaceStatementVerified marketplace(Statement st, String code, ContractVersion contract,
            List<SLine> lines, Map<String, Object> header, List<Row> rows, List<ExceptionDraft> drafts) {
        List<MarketplaceStatementVerified.Item> sales = new ArrayList<>();
        List<MarketplaceStatementVerified.Item> returns = new ArrayList<>();
        List<MarketplaceStatementVerified.Reimbursement> reimbursements = new ArrayList<>();
        List<MarketplaceStatementVerified.Fee> fees = new ArrayList<>();
        List<MarketplaceStatementVerified.ReserveHeld> held = new ArrayList<>();
        List<WalletStatementVerified.CarryForward> released = new ArrayList<>();
        List<WalletStatementVerified.CarryForward> carried = new ArrayList<>();
        ContractTerms terms = contract == null ? null : contract.terms();
        int vatBp = terms == null || terms.vatRateBp() == null ? 0 : terms.vatRateBp();
        long net = 0;
        String month = st.statementDate().toString().substring(0, 7);
        for (SLine l : lines) {
            String type = l.text("lineType") == null ? "ADJUSTMENT" : l.text("lineType");
            List<String> ex = new ArrayList<>();
            net += l.amountMinor();
            switch (type) {
                case "SALE", "RETURN" -> {
                    long gross = Math.abs(l.num("grossMinor"));
                    long vat = BigDecimal.valueOf(gross).multiply(BigDecimal.valueOf(vatBp))
                            .divide(BigDecimal.valueOf(10_000L + vatBp), 0, RoundingMode.HALF_UP).longValueExact();
                    int qty = Math.max(1, Math.abs(l.p().path("qty").asInt(1)));
                    String sku = l.text("sku");
                    LocalDate on = l.txnDate() != null ? l.txnDate() : st.statementDate();
                    long cost = sku == null ? 0 : qty * unitCost(st.entityId(), sku, on);
                    Integer lineNo = l.p().hasNonNull("lineNo") ? l.p().get("lineNo").asInt() : null;
                    MarketplaceStatementVerified.Item item = new MarketplaceStatementVerified.Item(l.id(),
                            l.text("orderRef"), lineNo, sku, qty, gross, gross - vat, vat, "EG-VAT-14", cost);
                    (type.equals("SALE") ? sales : returns).add(item);
                    rows.add(new Row(l, type, "OTHER", "NONE", null, null, l.text("orderRef"), null, null, null, sku,
                            qty, gross - vat, vat, cost, null, 0, 0, ex));
                }
                case "REIMBURSEMENT" -> {
                    reimbursements.add(new MarketplaceStatementVerified.Reimbursement(l.id(), l.text("orderRef"),
                            Math.abs(l.amountMinor())));
                    rows.add(row(l, type, "OTHER", "NONE", null, null, l.text("orderRef"), null, null, null, null, 0,
                            0, ex));
                }
                case "FEE" -> {
                    long feeNet = Math.abs(l.num("feeNetMinor"));
                    long feeVat = Math.abs(l.num("feeVatMinor"));
                    if (feeNet == 0 && feeVat == 0) {
                        feeNet = Math.abs(l.amountMinor());
                    }
                    fees.add(new MarketplaceStatementVerified.Fee(l.id(), l.text("orderRef"),
                            l.text("feeType") == null ? "OTHER" : l.text("feeType"), feeNet, feeVat));
                    rows.add(row(l, type, "OTHER", "NONE", null, null, l.text("orderRef"), null, null, null,
                            "FEEINV:" + code + ":" + month, feeNet, feeVat, ex));
                }
                case "RESERVE_HELD" -> {
                    held.add(new MarketplaceStatementVerified.ReserveHeld(l.id(), Math.abs(l.amountMinor())));
                    rows.add(row(l, type, "OTHER", "NONE", null, null, null, null, null, null,
                            "RESERVE:" + st.statementKey(), 0, 0, ex));
                }
                case "RESERVE_RELEASED", "CARRY_FORWARD" -> {
                    String from = l.text("reference") != null ? l.text("reference") : l.reference();
                    String key = (type.equals("RESERVE_RELEASED") ? "RESERVE:" : "PROVIDER_AP:") + from;
                    if (from == null || itemBalance(st.entityId(), key) == 0) {
                        ex.add("STATEMENT_GAP");
                        drafts.add(draft(st, ExceptionType.STATEMENT_GAP, "STATEMENT_GAP:" + st.id() + ":" + l.lineNo(),
                                null, null, l, Math.abs(l.amountMinor()), Map.of("openItemKey", key)));
                    }
                    (type.equals("RESERVE_RELEASED") ? released : carried).add(
                            new WalletStatementVerified.CarryForward(l.id(), from, Math.abs(l.amountMinor())));
                    rows.add(row(l, type, "OTHER", "STATEMENT_REF", null, null, null, null, null, null, key, 0, 0, ex));
                }
                default -> rows.add(row(l, "ADJUSTMENT", "ADJUSTMENT", "NONE", null, null, null, null, null, null,
                        null, 0, 0, ex));
            }
        }
        Long declared = (Long) header.get("declared_net");
        return new MarketplaceStatementVerified(st.id(), st.statementKey(), st.counterpartyId(), code,
                st.statementDate(), (LocalDate) header.get("period_start"), (LocalDate) header.get("period_end"),
                st.statementRef(), declared == null ? net : declared, sales, returns, reimbursements, fees, held,
                released, carried);
    }

    // --- helpers --------------------------------------------------------------------------------------------------

    private static Row row(SLine l, String kind, String role, String method, UUID shipmentId, String awb,
            String orderNumber, String txRef, String caseRef, String payoutRef, String key, long fees, long vat,
            List<String> ex) {
        return new Row(l, kind, role, method, shipmentId, awb, orderNumber, txRef, caseRef, payoutRef, null, null,
                null, null, null, key, fees, vat, ex);
    }

    private ExceptionDraft draft(Statement st, ExceptionType type, String key, UUID shipmentId, String awb, SLine l,
            long exposure, Map<String, Object> facts) {
        ObjectNode evidence = json.valueToTree(facts);
        evidence.put("statementKey", st.statementKey());
        String evidenceKey = key.length() > ExceptionDraft.MAX_EVIDENCE_KEY_LENGTH
                ? key.substring(0, ExceptionDraft.MAX_EVIDENCE_KEY_LENGTH) : key;
        return new ExceptionDraft(st.entityId(), type, evidenceKey, st.counterpartyId(), shipmentId,
                awb == null || awb.isBlank() ? null : awb.replaceAll("\\s", ""), st.id(),
                l == null ? List.of() : List.of(l.id()), Math.max(0, exposure), st.currency(),
                l != null && l.txnDate() != null ? l.txnDate() : st.statementDate(), evidence);
    }

    static long bp(long amount, int basisPoints) {
        return BigDecimal.valueOf(amount).multiply(BigDecimal.valueOf(basisPoints))
                .divide(BigDecimal.valueOf(10_000L), 0, RoundingMode.HALF_UP).longValueExact();
    }

    /** {@code round(gross x bp / 10000) + flatMinor} of a {@code {bp, flatMinor}} terms member, or null. */
    static Long bpFlat(ContractTerms terms, String member, long gross) {
        if (terms == null || !(terms.extension(member) instanceof Map<?, ?> m)) {
            return null;
        }
        long rate = m.get("bp") instanceof Number n ? n.longValue() : 0;
        long flat = m.get("flatMinor") instanceof Number n ? n.longValue() : 0;
        return bp(gross, (int) rate) + flat;
    }

    private List<SLine> lines(UUID statementId) {
        return jdbc.sql("""
                        select l.id, l.line_no, l.amount_minor, l.txn_date, l.reference, l.payload::text as payload
                        from intake.v_statement_line l where l.statement_id = :s order by l.line_no, l.id
                        """)
                .param("s", statementId)
                .query((rs, n) -> {
                    String p = rs.getString("payload");
                    return new SLine(rs.getObject("id", UUID.class), rs.getInt("line_no"), rs.getLong("amount_minor"),
                            rs.getObject("txn_date", LocalDate.class), rs.getString("reference"),
                            p == null ? json.createObjectNode() : json.readTree(p));
                })
                .list();
    }

    private Map<String, Object> header(UUID statementId) {
        return jdbc.sql("""
                        select s.opening_balance_minor, s.closing_balance_minor, s.declared_net_minor, s.period_start,
                               s.period_end
                        from intake.v_statement s where s.id = :s
                        """)
                .param("s", statementId)
                .query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("opening", rs.getLong("opening_balance_minor"));
                    m.put("closing", rs.getLong("closing_balance_minor"));
                    m.put("declared_net", rs.getObject("declared_net_minor") == null ? null
                            : rs.getLong("declared_net_minor"));
                    m.put("period_start", rs.getObject("period_start", LocalDate.class));
                    m.put("period_end", rs.getObject("period_end", LocalDate.class));
                    return m;
                })
                .single();
    }

    private Map<String, Object> shipment(UUID entityId, String awb) {
        return jdbc.sql("""
                        select s.id, s.awb, s.order_id,
                               coalesce(s.final_cod_minor, s.expected_cod_minor, 0) as final_cod_minor,
                               s.zone, s.declared_weight_grams
                        from commerce.v_shipment s
                        where s.entity_id = :e and s.awb_normalized = commerce.fn_normalize_awb(:awb)
                        limit 1
                        """)
                .param("e", entityId).param("awb", awb)
                .query().listOfRows().stream().findFirst().orElse(null);
    }

    private Map<String, Object> transaction(UUID entityId, String providerCode, String ref) {
        return jdbc.sql("""
                        select t.order_id, t.amount_minor from commerce.v_payment_transaction t
                        where t.entity_id = :e and t.transaction_ref = :ref
                          and (t.provider_code is null or t.provider_code = :code)
                        limit 1
                        """)
                .param("e", entityId).param("ref", ref).param("code", providerCode)
                .query().listOfRows().stream().findFirst().orElse(null);
    }

    private long itemBalance(UUID entityId, String key) {
        return jdbc.sql("""
                        select coalesce(sum(o.balance_minor), 0) from ledger.v_open_item o
                        where o.entity_id = :e and o.item_key = :key
                        """)
                .param("e", entityId).param("key", key).query(Long.class).single();
    }

    private long unitCost(UUID entityId, String sku, LocalDate on) {
        Long cost = jdbc.sql("select commerce.fn_unit_cost(:e, :sku, :on)")
                .param("e", entityId).param("sku", sku).param("on", on).query(Long.class).optional().orElse(null);
        return cost == null ? 0 : cost;
    }

    /** r2c 7.4: a negative statement closes once a later carry-forward clears its PROVIDER_AP key. */
    private void closeCarried(Statement st, String statementKey) {
        Optional<UUID> earlier = jdbc.sql("""
                        select s.id from intake.v_statement s
                        where s.entity_id = :e and s.statement_key = :key and s.state = 'POSTED'
                        """)
                .param("e", st.entityId()).param("key", statementKey).query(UUID.class).optional();
        earlier.ifPresent(id -> posting.transition(id, "POSTED", "CLOSED", "SYSTEM",
                "deficit carried forward by " + st.statementKey()));
    }

    private void insert(Statement st, ContractVersion contract, List<Row> rows, String status) {
        UUID tenant = TenantContext.require();
        for (Row r : rows) {
            jdbc.sql("""
                            insert into settlement.settlement_line (id, tenant_id, entity_id, statement_id,
                                statement_line_id, line_no, statement_key, statement_date, revision, provider_party_id,
                                contract_id, line_role, match_method, status, shipment_id, awb, awb_normalized,
                                order_number, currency, charged_fees_minor, charged_vat_minor, net_minor,
                                exception_types, created_at, line_kind, transaction_ref, case_ref, payout_ref, sku, qty,
                                item_net_minor, item_vat_minor, cost_minor, open_item_key)
                            select :id, :tenant, s.entity_id, s.id, :lineId, :lineNo, s.statement_key, s.statement_date,
                                   s.revision, s.counterparty_party_id, :contract, :role, :method, :status, :shipment,
                                   cast(:awb as text),
                                   case when cast(:awb as text) is null then null
                                        else commerce.fn_normalize_awb(cast(:awb as text)) end,
                                   :orderNumber, s.currency, :fees, :vat, :net, cast(:types as text[]),
                                   :now, :kind, :tx, :caseRef, :payoutRef, :sku, :qty, :itemNet, :itemVat, :cost, :key
                            from intake.v_statement s where s.id = :statement
                            """)
                    .param("id", Ids.newId()).param("tenant", tenant).param("lineId", r.line().id())
                    .param("lineNo", r.line().lineNo())
                    .param("contract", contract == null ? null : contract.contractId())
                    .param("role", r.role()).param("method", r.method()).param("status", status)
                    .param("shipment", r.shipmentId()).param("awb", r.awb()).param("orderNumber", r.orderNumber())
                    .param("fees", r.chargedFees()).param("vat", r.chargedVat()).param("net", r.line().amountMinor())
                    .param("types", "{" + String.join(",", r.exceptions()) + "}")
                    .param("now", java.time.OffsetDateTime.ofInstant(clock.instant(), java.time.ZoneOffset.UTC))
                    .param("kind", r.kind()).param("tx", r.transactionRef()).param("caseRef", r.caseRef())
                    .param("payoutRef", r.payoutRef()).param("sku", r.sku()).param("qty", r.qty())
                    .param("itemNet", r.itemNet()).param("itemVat", r.itemVat()).param("cost", r.cost())
                    .param("key", r.openItemKey()).param("statement", st.id())
                    .update();
        }
    }
}
