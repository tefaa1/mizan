package app.mizan.payables.internal;

import app.mizan.payables.web.AllocationDto;
import app.mizan.payables.web.BillDetail;
import app.mizan.payables.web.BillLineDto;
import app.mizan.payables.web.BillSummary;
import app.mizan.payables.web.PayablesReport;
import app.mizan.payables.web.PaymentDetail;
import app.mizan.payables.web.PaymentRunDetail;
import app.mizan.payables.web.PaymentRunSummary;
import app.mizan.payables.web.PaymentSummary;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/** Reads for the payables screens (B1, B2, B5, B6, B9, B10, B13). */
@Service
@Transactional(readOnly = true)
public class PayablesQueries {

    private final PaySupport s;
    private final BillService bills;

    PayablesQueries(PaySupport s, BillService bills) {
        this.s = s;
        this.bills = bills;
    }

    static int page(Integer page) {
        return page == null || page < 0 ? 0 : page;
    }

    static int size(Integer size) {
        return size == null || size < 1 ? 50 : Math.min(size, 200);
    }

    // --- bills ------------------------------------------------------------------------------------------------------

    public PageResponse<BillSummary> bills(UUID entityId, String kind, String state, UUID partyId, LocalDate dueFrom,
            LocalDate dueTo, String q, Integer page, Integer size) {
        String where = """
                 where b.entity_id = :e and (cast(:kind as text) is null or b.kind = :kind)
                  and (cast(:state as text) is null or b.state = :state)
                  and (cast(:party as uuid) is null or b.party_id = :party)
                  and (cast(:dueFrom as date) is null or b.due_date >= :dueFrom)
                  and (cast(:dueTo as date) is null or b.due_date <= :dueTo)
                  and (cast(:q as text) is null or b.number ilike '%' || :q || '%'
                       or b.vendor_invoice_number ilike '%' || :q || '%' or p.name_en ilike '%' || :q || '%')
                """;
        int pg = page(page);
        int sz = size(size);
        var countSql = s.jdbc.sql("select count(*) from payables.bill b left join public.party p on p.id = b.party_id"
                + where);
        var listSql = s.jdbc.sql("""
                        select b.id, b.number, b.kind, b.state, b.party_id, p.name_en, b.vendor_invoice_number,
                               b.bill_date, b.due_date, b.currency, b.total_minor,
                               b.total_minor - b.cleared_minor - b.settled_externally_minor as open_minor,
                               b.evidence_status, b.on_hold, b.source, b.version
                        from payables.bill b left join public.party p on p.id = b.party_id""" + where
                + " order by b.due_date, b.number limit :limit offset :offset");
        for (var stmt : List.of(countSql, listSql)) {
            stmt.param("e", entityId).param("kind", kind).param("state", state).param("party", partyId)
                    .param("dueFrom", dueFrom).param("dueTo", dueTo).param("q", q == null || q.isBlank() ? null : q);
        }
        long total = countSql.query(Long.class).single();
        List<BillSummary> items = listSql.param("limit", sz).param("offset", pg * sz)
                .query((rs, n) -> new BillSummary(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getObject(5, UUID.class), rs.getString(6), rs.getString(7),
                        rs.getObject(8, LocalDate.class), rs.getObject(9, LocalDate.class), rs.getString(10),
                        rs.getLong(11), rs.getLong(12), rs.getString(13), rs.getBoolean(14), rs.getString(15),
                        rs.getInt(16)))
                .list();
        return PageResponse.of(items, pg, sz, total);
    }

    public BillDetail bill(UUID entityId, UUID id) {
        BillDetail d = s.jdbc.sql("""
                        select b.*, p.name_en as party_name,
                               b.total_minor - b.cleared_minor - b.settled_externally_minor as open_minor,
                               b.duplicate_suspects::text as dup, b.policy_flags::text as flags
                        from payables.bill b left join public.party p on p.id = b.party_id
                        where b.id = :id and b.entity_id = :e""")
                .param("id", id).param("e", entityId)
                .query((rs, n) -> detail(rs, lines(id))).optional()
                .orElseThrow(() -> DomainException.notFound("Bill", id));
        return d;
    }

    private BillDetail detail(ResultSet rs, List<BillLineDto> lines) throws SQLException {
        Array attachments = rs.getArray("attachment_document_ids");
        List<UUID> docs = attachments == null ? List.of()
                : Arrays.stream((Object[]) attachments.getArray()).map(o -> (UUID) o).toList();
        return new BillDetail(rs.getObject("id", UUID.class), rs.getString("number"), rs.getString("kind"),
                rs.getString("state"), rs.getObject("party_id", UUID.class), rs.getString("party_kind"),
                rs.getString("party_name"), rs.getString("vendor_invoice_number"),
                rs.getObject("bill_date", LocalDate.class), rs.getObject("received_on", LocalDate.class),
                rs.getObject("due_date", LocalDate.class), rs.getString("currency"), rs.getString("category"),
                rs.getString("description"), rs.getLong("net_minor"), rs.getLong("vat_minor"),
                rs.getLong("rc_vat_minor"), rs.getLong("total_minor"), rs.getLong("allocated_minor"),
                rs.getLong("cleared_minor"), rs.getLong("settled_externally_minor"), rs.getLong("open_minor"),
                rs.getString("wht_tax_code"), rs.getString("source"), rs.getObject("e_invoice_document_id", UUID.class),
                rs.getString("evidence_status"), rs.getObject("advance_payment_id", UUID.class),
                rs.getObject("related_bill_id", UUID.class), rs.getBoolean("on_hold"), rs.getString("hold_reason"),
                rs.getString("consignment_ref"), s.read(rs.getString("dup")), s.read(rs.getString("flags")),
                rs.getObject("approval_request_id", UUID.class), rs.getObject("approved_on", LocalDate.class),
                rs.getObject("paid_on", LocalDate.class), rs.getObject("voided_on", LocalDate.class),
                rs.getObject("scheduled_run_id", UUID.class), docs, lines, rs.getInt("version"));
    }

    List<BillLineDto> lines(UUID billId) {
        return s.jdbc.sql("select * from payables.bill_line where bill_id = :id order by line_no")
                .param("id", billId)
                .query((rs, n) -> new BillLineDto(rs.getObject("id", UUID.class), rs.getInt("line_no"),
                        rs.getString("description"), rs.getString("item_code"), rs.getString("sku"),
                        rs.getObject("quantity", BigDecimal.class), (Long) rs.getObject("unit_price_minor"),
                        rs.getLong("net_minor"), rs.getInt("vat_rate_bp"), rs.getLong("vat_minor"),
                        rs.getLong("rc_vat_minor"), rs.getString("tax_code"), rs.getString("vat_treatment"),
                        rs.getObject("account_id", UUID.class), rs.getString("account_code"),
                        rs.getObject("suggested_account_id", UUID.class), rs.getString("suggestion_source"),
                        rs.getString("cost_center"), rs.getString("expense_category"), rs.getString("cost_component"),
                        rs.getObject("receipt_document_id", UUID.class)))
                .list();
    }

    // --- payments ---------------------------------------------------------------------------------------------------

    public PageResponse<PaymentSummary> payments(UUID entityId, String kind, String state, UUID partyId, UUID runId,
            Integer page, Integer size) {
        String where = """
                 where p.entity_id = :e and (cast(:kind as text) is null or p.kind = :kind)
                  and (cast(:state as text) is null or p.state = :state)
                  and (cast(:party as uuid) is null or p.party_id = :party)
                  and (cast(:run as uuid) is null or p.run_id = :run)
                """;
        int pg = page(page);
        int sz = size(size);
        long total = s.jdbc.sql("select count(*) from payables.payment p" + where).param("e", entityId)
                .param("kind", kind).param("state", state).param("party", partyId).param("run", runId)
                .query(Long.class).single();
        List<PaymentSummary> items = s.jdbc.sql(PaymentRow.SELECT + where
                        + " order by p.created_at desc, p.number limit :limit offset :offset")
                .param("e", entityId).param("kind", kind).param("state", state).param("party", partyId)
                .param("run", runId).param("limit", sz).param("offset", pg * sz)
                .query(PaymentRow::map).list().stream().map(this::summary).toList();
        return PageResponse.of(items, pg, sz, total);
    }

    PaymentSummary summary(PaymentRow p) {
        return new PaymentSummary(p.id(), p.number(), p.kind(), p.method(), p.state(), p.partyId(),
                partyName(p.partyId()), p.runId(), p.runNumber(), p.currency(), p.grossMinor(), p.discountMinor(),
                p.whtMinor(), p.amountMinor(), p.neededBy(), p.chequeNumber(), p.releasedOn(), p.clearedOn(),
                p.version());
    }

    public PaymentDetail payment(UUID entityId, UUID id) {
        PaymentRow p = s.jdbc.sql(PaymentRow.SELECT + " where p.id = :id and p.entity_id = :e").param("id", id)
                .param("e", entityId).query(PaymentRow::map).optional()
                .orElseThrow(() -> DomainException.notFound("Payment", id));
        Map<String, Object> extra = s.jdbc.sql("""
                        select presented_on, failed_on, failure_reason, match_group_id from payables.payment
                        where id = :id""").param("id", id).query().singleRow();
        return new PaymentDetail(p.id(), p.number(), p.kind(), p.method(), p.state(), p.partyId(),
                partyName(p.partyId()), p.refundId(), p.runId(), p.runNumber(), p.moneyAccountId(), p.currency(),
                p.grossMinor(), p.discountMinor(), p.whtMinor(), p.amountMinor(), p.purpose(), p.neededBy(),
                p.chequeNumber(), p.chequeDate(), p.inTransitKey(), p.advanceKey(), p.advanceOpenMinor(),
                p.approvalRequestId(), p.releasedOn(), date(extra.get("presented_on")), p.clearedOn(),
                date(extra.get("failed_on")), (String) extra.get("failure_reason"),
                (UUID) extra.get("match_group_id"), allocations(p.allocations()), p.version());
    }

    List<AllocationDto> allocations(String json) {
        List<AllocationDto> out = new ArrayList<>();
        for (JsonNode a : s.read(json)) {
            out.add(new AllocationDto(a.hasNonNull("billId") ? UUID.fromString(a.get("billId").asString()) : null,
                    a.path("openItemKey").asString(), a.path("accountKey").asString(), a.path("amountMinor").asLong(),
                    a.path("discountMinor").asLong(0), a.path("whtMinor").asLong(0),
                    a.hasNonNull("whtBaseMinor") ? a.get("whtBaseMinor").asLong() : null,
                    a.path("whtTaxCode").asString(null)));
        }
        return out;
    }

    // --- runs -------------------------------------------------------------------------------------------------------

    public PageResponse<PaymentRunSummary> runs(UUID entityId, String state, Integer page, Integer size) {
        int pg = page(page);
        int sz = size(size);
        long total = s.jdbc.sql("""
                        select count(*) from payables.payment_run where entity_id = :e
                          and (cast(:state as text) is null or state = :state)""")
                .param("e", entityId).param("state", state).query(Long.class).single();
        List<PaymentRunSummary> items = s.jdbc.sql("""
                        select id, number, state, money_account_id, currency, proposed_on, value_date, total_minor,
                               transfer_total_minor, cheque_total_minor, payment_count, version
                        from payables.payment_run where entity_id = :e
                          and (cast(:state as text) is null or state = :state)
                        order by number desc limit :limit offset :offset""")
                .param("e", entityId).param("state", state).param("limit", sz).param("offset", pg * sz)
                .query((rs, n) -> new PaymentRunSummary(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getString(3), rs.getObject(4, UUID.class), rs.getString(5),
                        rs.getObject(6, LocalDate.class), rs.getObject(7, LocalDate.class), rs.getLong(8),
                        rs.getLong(9), rs.getLong(10), rs.getInt(11), rs.getInt(12)))
                .list();
        return PageResponse.of(items, pg, sz, total);
    }

    public PaymentRunDetail run(UUID entityId, UUID id) {
        List<PaymentSummary> payments = s.jdbc.sql(PaymentRow.SELECT + " where p.run_id = :id order by p.number")
                .param("id", id).query(PaymentRow::map).list().stream().map(this::summary).toList();
        return s.jdbc.sql("select * from payables.payment_run where id = :id and entity_id = :e")
                .param("id", id).param("e", entityId)
                .query((rs, n) -> {
                    JsonNode files = s.read(rs.getString("files"));
                    JsonNode current = RunService.currentFile(files).orElse(null);
                    return new PaymentRunDetail(rs.getObject("id", UUID.class), rs.getString("number"),
                            rs.getString("state"), rs.getObject("money_account_id", UUID.class),
                            rs.getString("currency"), rs.getObject("proposed_on", LocalDate.class),
                            rs.getObject("value_date", LocalDate.class), rs.getInt("horizon_business_days"),
                            rs.getObject("horizon_date", LocalDate.class), rs.getLong("floor_minor"),
                            rs.getLong("projected_balance_minor"), rs.getLong("total_minor"),
                            rs.getLong("transfer_total_minor"), rs.getLong("cheque_total_minor"),
                            rs.getInt("payment_count"), s.read(rs.getString("proposal")), payments, files,
                            rs.getObject("prepared_by", UUID.class), rs.getObject("approval_request_id", UUID.class),
                            rs.getObject("approved_at", OffsetDateTime.class), rs.getObject("released_by", UUID.class),
                            rs.getObject("released_on", LocalDate.class),
                            current == null ? null : UUID.fromString(current.path("documentId").asString()),
                            current == null ? null : current.path("sha256Hex").asString(), rs.getInt("version"));
                })
                .optional().orElseThrow(() -> DomainException.notFound("Payment run", id));
    }

    // --- reports (B13) ----------------------------------------------------------------------------------------------

    public PayablesReport report(UUID entityId, String report, LocalDate asOf, LocalDate from, LocalDate to) {
        LocalDate date = asOf == null ? s.today() : asOf;
        String currency = s.entity(entityId).functionalCurrency();
        return switch (report) {
            case "ap-aging" -> apAging(entityId, date, currency);
            case "advances-and-cash" -> advancesAndCash(entityId, date, currency);
            case "withholding" -> withholding(entityId, from == null ? date.withDayOfMonth(1) : from,
                    to == null ? date : to, currency);
            default -> throw DomainException.notFound("Report", report);
        };
    }

    private PayablesReport apAging(UUID entityId, LocalDate asOf, String currency) {
        UUID calendar = s.entity(entityId).calendarId();
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Object> totals = new LinkedHashMap<>();
        for (String b : List.of("current", "1-5", "6-20", "21-40", "40+")) {
            totals.put(b, 0L);
        }
        s.jdbc.sql("""
                        select b.party_id, p.name_en, b.party_kind, b.number, b.vendor_invoice_number, b.due_date,
                               b.total_minor - b.cleared_minor - b.settled_externally_minor as open_minor,
                               case when b.due_date >= :d then 0
                                    else platform_business_days_between(:cal, b.due_date, :d) end as late
                        from payables.bill b join public.party p on p.id = b.party_id
                        where b.entity_id = :e and b.kind <> 'CREDIT_NOTE' and b.currency = :c
                          and b.state in ('APPROVED', 'SCHEDULED', 'PARTIALLY_PAID')
                        order by p.name_en, b.due_date""")
                .param("d", asOf).param("cal", calendar).param("e", entityId).param("c", currency)
                .query((rs, n) -> {
                    int late = rs.getInt("late");
                    String bucket = late <= 0 ? "current" : late <= 5 ? "1-5" : late <= 20 ? "6-20"
                            : late <= 40 ? "21-40" : "40+";
                    long open = rs.getLong("open_minor");
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("partyId", rs.getObject("party_id", UUID.class));
                    row.put("partyName", rs.getString("name_en"));
                    row.put("partyKind", rs.getString("party_kind"));
                    row.put("number", rs.getString("number"));
                    row.put("vendorInvoiceNumber", rs.getString("vendor_invoice_number"));
                    row.put("dueDate", rs.getObject("due_date", LocalDate.class));
                    row.put("bucket", bucket);
                    row.put("openMinor", open);
                    totals.merge(bucket, open, (a, b) -> (Long) a + (Long) b);
                    return rows.add(row);
                }).list();
        List<Map<String, Object>> weeks = s.jdbc.sql("""
                        select date_trunc('week', greatest(due_date, :d))::date as week_start,
                               sum(amount_minor)::bigint as amount
                        from payables.v_cash_expectation where entity_id = :e and currency = :c
                        group by 1 order by 1""")
                .param("d", asOf).param("e", entityId).param("c", currency).query().listOfRows();
        totals.put("cashRequirements", weeks);
        return new PayablesReport("ap-aging", asOf, currency, rows, totals);
    }

    private PayablesReport advancesAndCash(UUID entityId, LocalDate asOf, String currency) {
        List<Map<String, Object>> rows = new ArrayList<>(s.jdbc.sql("""
                        select 'ADVANCE' as row_kind, p.party_id, pt.name_en as party_name, p.number, p.purpose,
                               p.amount_minor, p.amount_minor - p.advance_settled_minor - p.advance_returned_minor
                                   as open_minor, p.released_on
                        from payables.payment p join public.party pt on pt.id = p.party_id
                        where p.entity_id = :e and p.kind = 'ADVANCE' and p.state = 'CLEARED'
                          and p.amount_minor > p.advance_settled_minor + p.advance_returned_minor
                        order by p.released_on""").param("e", entityId).query().listOfRows());
        rows.addAll(s.jdbc.sql("""
                        select 'CASH_BOX' as row_kind, m.id as money_account_id, m.code, m.name,
                               m.cash_balance_minor as balance_minor
                        from banking.v_money_account m where m.entity_id = :e and m.kind = 'CASH_BOX'
                        order by m.code""").param("e", entityId).query().listOfRows());
        return new PayablesReport("advances-and-cash", asOf, currency, rows, Map.of());
    }

    private PayablesReport withholding(UUID entityId, LocalDate from, LocalDate to, String currency) {
        List<Map<String, Object>> rows = s.jdbc.sql("""
                        select a.party_id, p.name_en as party_name, p.tax_id, a.wht_tax_code,
                               sum(a.wht_base_minor)::bigint as base_minor, sum(a.wht_minor)::bigint as wht_minor,
                               count(distinct a.payment_id) as payments
                        from payables.v_payment_allocation a
                                 join payables.payment pm on pm.id = a.payment_id
                                 join public.party p on p.id = a.party_id
                        where a.entity_id = :e and a.wht_minor > 0
                          and a.payment_state in ('SENT', 'PRESENTED', 'CLEARED')
                          and pm.released_on between :f and :t
                        group by a.party_id, p.name_en, p.tax_id, a.wht_tax_code
                        order by p.name_en""")
                .param("e", entityId).param("f", from).param("t", to).query().listOfRows();
        long base = rows.stream().mapToLong(r -> ((Number) r.get("base_minor")).longValue()).sum();
        long wht = rows.stream().mapToLong(r -> ((Number) r.get("wht_minor")).longValue()).sum();
        return new PayablesReport("withholding", to, currency, rows, Map.of("baseMinor", base, "whtMinor", wht,
                "from", from, "to", to));
    }

    // --- helpers ----------------------------------------------------------------------------------------------------

    String partyName(UUID partyId) {
        return partyId == null ? null : s.findParty(partyId).map(p -> p.nameEn()).orElse(null);
    }

    private static LocalDate date(Object value) {
        return value == null ? null : value instanceof java.sql.Date d ? d.toLocalDate() : (LocalDate) value;
    }

    BillService bills() {
        return bills;
    }
}
