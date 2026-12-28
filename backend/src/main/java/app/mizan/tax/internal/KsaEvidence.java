package app.mizan.tax.internal;

import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.money.Currencies;
import app.mizan.platform.party.Parties;
import app.mizan.platform.party.Party;
import app.mizan.platform.party.PartyKind;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.text.ArabicText;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.tax.ReceivedDocument;
import app.mizan.tax.ReceivedDocumentParsed;
import app.mizan.tax.TaxJobs;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * KSA e-invoice evidence (r2c 2.4, 7.2, E5): a UBL 2.1 upload parsed into a RECEIVED row with its checks and a draft
 * bill request, or a QR (TLV) check against a bill. The evidence status is set once at insert.
 */
@Service
public class KsaEvidence {

    public static final int MAX_BYTES = 2 * 1024 * 1024;
    static final Pattern KSA_VAT = Pattern.compile("^3\\d{13}3$");
    static final Pattern CONSIGNMENT = Pattern.compile("^CN-[A-Z]{2}-\\d{4}-\\d{3}$");

    /** One check: {@code outcome} PASS, WARN, FAIL or NOT_APPLICABLE; {@code severity} decides the status. */
    public record Check(String code, String outcome, String expected, String actual, String severity) {

        Map<String, String> json() {
            Map<String, String> m = new LinkedHashMap<>();
            m.put("code", code);
            m.put("outcome", outcome);
            m.put("expected", expected);
            m.put("actual", actual);
            return m;
        }
    }

    /** The outcome of an upload or a QR check. */
    public record Result(UUID documentId, UUID duplicateOf, String evidenceStatus, boolean draftBillRequested) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppClock clock;
    private final AuditLog audit;
    private final JobQueue jobs;
    private final CurrentUser user;
    private final Parties parties;
    private final LegalEntities entities;
    private final EInvoiceRows rows;

    KsaEvidence(JdbcClient jdbc, JsonMapper json, AppClock clock, AuditLog audit, JobQueue jobs, CurrentUser user,
            Parties parties, LegalEntities entities, EInvoiceRows rows) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
        this.jobs = jobs;
        this.user = user;
        this.parties = parties;
        this.entities = entities;
        this.rows = rows;
    }

    // ------------------------------------------------------------------------------------------------------ UBL

    @Transactional
    public Result uploadUbl(UUID entityId, byte[] xml) {
        LegalEntity entity = ksaEntity(entityId);
        if (xml.length > MAX_BYTES) {
            throw new DomainException("file_too_large", "The file is larger than 2 MB.", HttpStatus.CONTENT_TOO_LARGE);
        }
        String sha = sha256(xml);
        Optional<UUID> duplicate = jdbc.sql("""
                        select id from tax.e_invoice_document
                        where entity_id = :e and source_format = 'UBL_2_1' and sha256_hex = :sha
                        """)
                .param("e", entityId).param("sha", sha).query(UUID.class).optional();
        if (duplicate.isPresent()) {
            String status = jdbc.sql("select evidence_status from tax.e_invoice_document where id = :id")
                    .param("id", duplicate.get()).query(String.class).single();
            return new Result(duplicate.get(), duplicate.get(), status, false);
        }
        UblParser.Node inv = UblParser.parse(xml);
        String currency = inv.text("DocumentCurrencyCode");
        int scale = scaleOf(currency == null ? entity.functionalCurrency() : currency);
        UblParser.Node seller = inv.at("AccountingSupplierParty", "Party");
        UblParser.Node buyer = inv.at("AccountingCustomerParty", "Party");
        String sellerVat = seller == null ? null : seller.text("PartyTaxScheme", "CompanyID");
        String sellerName = seller == null ? null : seller.text("PartyLegalEntity", "RegistrationName");
        String buyerVat = buyer == null ? null : buyer.text("PartyTaxScheme", "CompanyID");
        LocalDate issueDate = parseDate(inv.text("IssueDate"));
        UblParser.Node typeNode = inv.child("InvoiceTypeCode");
        String typeCode = inv.text("InvoiceTypeCode");
        String subtype = typeNode == null ? null : typeNode.attributes().get("name");
        UblParser.Node monetary = inv.child("LegalMonetaryTotal");
        BigDecimal lineExtension = amount(monetary, "LineExtensionAmount");
        BigDecimal taxExclusive = amount(monetary, "TaxExclusiveAmount");
        BigDecimal taxInclusive = amount(monetary, "TaxInclusiveAmount");
        BigDecimal prepaid = Optional.ofNullable(amount(monetary, "PrepaidAmount")).orElse(BigDecimal.ZERO);
        BigDecimal payable = amount(monetary, "PayableAmount");
        List<UblParser.Node> taxTotals = inv.all("TaxTotal");
        BigDecimal taxAmount = taxTotals.isEmpty() ? null : amount(taxTotals.getFirst(), "TaxAmount");
        UblParser.Node withSubtotals = taxTotals.stream().filter(t -> t.child("TaxSubtotal") != null).findFirst()
                .orElse(null);
        Map<String, Party> byTax = rows.partiesByTaxId();
        Party vendor = byTax.get(EInvoiceRows.taxKey(sellerVat));
        if (vendor != null && vendor.kind() != PartyKind.SUPPLIER && vendor.kind() != PartyKind.TAX_AUTHORITY) {
            vendor = null;
        }
        String qrText = null;
        for (UblParser.Node ref : inv.all("AdditionalDocumentReference")) {
            if ("QR".equals(ref.text("ID"))) {
                qrText = ref.text("Attachment", "EmbeddedDocumentBinaryObject");
            }
        }
        Optional<QrTlv.Decoded> qr = QrTlv.decode(qrText);
        String orderRef = inv.text("OrderReference", "ID");

        List<Check> checks = new ArrayList<>();
        checks.add(check("UBL_PROFILE", "reporting:1.0".equals(inv.text("ProfileID")), "reporting:1.0",
                inv.text("ProfileID"), "WARN"));
        boolean typeOk = typeCode != null && List.of("388", "381", "383").contains(typeCode) && subtype != null
                && subtype.matches("^0[12][0-9]{5}$");
        checks.add(check("UBL_TYPE_CODE", typeOk, "388/381/383 with name 0[12]xxxxx", typeCode + "/" + subtype,
                "INVALID"));
        String badScale = firstBadScale(inv, scale);
        checks.add(check("UBL_AMOUNT_SCALE", badScale == null, "at most " + scale + " decimals", badScale,
                "INVALID"));
        checks.add(check("CURRENCY", entity.functionalCurrency().equals(currency), entity.functionalCurrency(),
                currency, "MISMATCH"));
        checks.add(check("SELLER_VAT_FORMAT", sellerVat != null && KSA_VAT.matcher(sellerVat).matches(),
                "15 digits starting and ending with 3", sellerVat, "INVALID"));
        String entityVat = entity.settings() == null ? null : entity.settings().path("vatNumber").asString(null);
        checks.add(check("BUYER_VAT_MATCHES_ENTITY", buyerVat != null && buyerVat.equals(entityVat), entityVat,
                buyerVat, "MISMATCH"));
        checks.add(check("VENDOR_KNOWN", vendor != null, "a supplier with this VAT number",
                vendor == null ? null : vendor.code(), "WARN"));
        BigDecimal lineSum = BigDecimal.ZERO;
        for (UblParser.Node line : inv.all("InvoiceLine")) {
            lineSum = lineSum.add(Optional.ofNullable(amount(line, "LineExtensionAmount")).orElse(BigDecimal.ZERO));
        }
        checks.add(check("LINE_SUM", lineExtension != null && lineSum.compareTo(lineExtension) == 0,
                str(lineExtension), str(lineSum), "MISMATCH"));
        boolean taxSum = withSubtotals != null;
        BigDecimal subtotalSum = BigDecimal.ZERO;
        List<BigDecimal> percents = new ArrayList<>();
        if (withSubtotals != null) {
            for (UblParser.Node sub : withSubtotals.all("TaxSubtotal")) {
                BigDecimal taxable = amount(sub, "TaxableAmount");
                BigDecimal tax = amount(sub, "TaxAmount");
                BigDecimal percent = dec(sub.text("TaxCategory", "Percent"));
                percents.add(percent);
                subtotalSum = subtotalSum.add(tax == null ? BigDecimal.ZERO : tax);
                if (taxable == null || tax == null || percent == null || taxable.multiply(percent)
                        .divide(BigDecimal.valueOf(100), scale, RoundingMode.HALF_UP).compareTo(tax) != 0) {
                    taxSum = false;
                }
            }
            BigDecimal total = amount(withSubtotals, "TaxAmount");
            taxSum = taxSum && total != null && total.compareTo(subtotalSum) == 0;
        }
        checks.add(check("TAX_SUM", taxSum, str(subtotalSum), str(taxAmount), "MISMATCH"));
        boolean totals = taxExclusive != null && taxAmount != null && taxInclusive != null
                && taxExclusive.add(taxAmount).compareTo(taxInclusive) == 0
                && (payable == null || payable.compareTo(taxInclusive.subtract(prepaid)) == 0);
        checks.add(check("TOTALS_CONSISTENT", totals, str(taxInclusive), str(taxExclusive == null || taxAmount == null
                ? null : taxExclusive.add(taxAmount)), "MISMATCH"));
        List<Integer> knownRates = jdbc.sql("""
                        select distinct rate_bp from tax.v_tax_code
                        where country_pack = 'KSA' and effective_from <= :d
                          and (effective_to is null or effective_to >= :d)
                        """)
                .param("d", issueDate == null ? clock.today() : issueDate).query(Integer.class).list();
        String unknown = percents.stream().filter(p -> p == null
                        || !knownRates.contains(p.movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValue()))
                .map(KsaEvidence::str).findFirst().orElse(null);
        checks.add(check("TAX_RATE_KNOWN", unknown == null && !percents.isEmpty(), "a KSA rate in force", unknown,
                "MISMATCH"));
        checks.add(check("QR_PRESENT", qrText != null, "embedded QR", qrText == null ? null : "present", "WARN"));
        if (qrText == null) {
            checks.add(na("QR_DECODES"));
            checks.add(na("QR_MATCHES_XML"));
        } else {
            checks.add(check("QR_DECODES", qr.isPresent(), "Base64 TLV with tags 1-5", qr.isPresent() ? "decoded"
                    : "not decodable", "MISMATCH"));
            if (qr.isEmpty()) {
                checks.add(na("QR_MATCHES_XML"));
            } else {
                QrTlv.Decoded q = qr.get();
                boolean matches = Objects.equals(q.tag(2), sellerVat) && q.date().equals(Optional.ofNullable(issueDate))
                        && decEq(q.tag(4), taxInclusive) && decEq(q.tag(5), taxAmount);
                checks.add(check("QR_MATCHES_XML", matches, sellerVat + "|" + issueDate + "|" + str(taxInclusive)
                        + "|" + str(taxAmount), q.tag(2) + "|" + q.date().orElse(null) + "|" + q.tag(4) + "|"
                        + q.tag(5), "MISMATCH"));
            }
        }
        checks.add(phase2(qr, subtype));
        if (orderRef == null) {
            checks.add(na("CONSIGNMENT_REF_FORMAT"));
        } else {
            checks.add(check("CONSIGNMENT_REF_FORMAT", CONSIGNMENT.matcher(orderRef).matches(), "CN-XX-0000-000",
                    orderRef, "WARN"));
        }
        String status = status(checks);
        String consignment = orderRef != null && CONSIGNMENT.matcher(orderRef).matches() ? orderRef : null;

        String documentType = switch (Optional.ofNullable(typeCode).orElse("")) {
            case "381" -> "CREDIT_NOTE";
            case "383" -> "DEBIT_NOTE";
            default -> "INVOICE";
        };
        String costComponent = vendor == null ? null : vendor.settings() == null ? null
                : vendor.settings().path("costComponent").asString(null);
        List<ReceivedDocument.Line> lines = new ArrayList<>();
        List<EtaDocumentParser.LineJson> lineJson = new ArrayList<>();
        int no = 0;
        for (UblParser.Node line : inv.all("InvoiceLine")) {
            no++;
            String itemCode = line.text("Item", "SellersItemIdentification", "ID");
            boolean isSku = itemCode != null && jdbc.sql("""
                            select count(*) from commerce.v_product where sku = :sku
                            """).param("sku", itemCode).query(Long.class).single() > 0;
            UblParser.Node qtyNode = line.child("InvoicedQuantity");
            BigDecimal qty = dec(line.text("InvoicedQuantity"));
            String category = line.text("Item", "ClassifiedTaxCategory", "ID");
            BigDecimal percent = dec(line.text("Item", "ClassifiedTaxCategory", "Percent"));
            int rateBp = percent == null ? 0 : percent.movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValue();
            String code = "S".equals(category) ? "KSA-VAT-15-IN" : "E".equals(category) ? "KSA-EXEMPT"
                    : "KSA-OUT-OF-SCOPE";
            long net = minor(amount(line, "LineExtensionAmount"));
            long vat = minor(line.child("TaxTotal") == null ? null : amount(line.child("TaxTotal"), "TaxAmount"));
            if (line.child("TaxTotal") == null) {
                vat = BigDecimal.valueOf(net).multiply(BigDecimal.valueOf(rateBp))
                        .divide(BigDecimal.valueOf(10_000), 0, RoundingMode.HALF_UP).longValue();
            }
            long discount = 0;
            for (UblParser.Node ac : line.all("AllowanceCharge")) {
                if ("false".equalsIgnoreCase(ac.text("ChargeIndicator"))) {
                    discount += minor(amount(ac, "Amount"));
                }
            }
            long unitPrice = minor(amount(line.child("Price"), "PriceAmount"));
            String component = isSku ? "GOODS" : costComponent != null ? costComponent : "OTHER";
            String unitType = qtyNode == null ? null : qtyNode.attributes().get("unitCode");
            lines.add(new ReceivedDocument.Line(no, line.text("Item", "Name"), itemCode, isSku ? itemCode : null, qty,
                    unitType, unitPrice, discount, net, category, code, rateBp, vat, component));
            lineJson.add(new EtaDocumentParser.LineJson(no, line.text("Item", "Name"), itemCode, unitType, qty,
                    unitPrice, discount, net, rateBp, vat, code));
        }
        long netMinor = minor(taxExclusive);
        long vatMinor = minor(taxAmount);
        ReceivedDocument document = new ReceivedDocument("UBL_2_1", inv.text("ID"), inv.text("UUID"), issueDate,
                inv.text("IssueTime"), typeCode, subtype,
                party(seller), party(buyer), currency, netMinor, vatMinor, netMinor + vatMinor, consignment, lines);
        List<String> referenced = new ArrayList<>();
        for (UblParser.Node br : inv.all("BillingReference")) {
            String u = Optional.ofNullable(br.text("InvoiceDocumentReference", "UUID"))
                    .orElse(br.text("InvoiceDocumentReference", "ID"));
            if (u != null) {
                referenced.add(u);
            }
        }
        UUID rawId = rows.storeRaw(entityId, "ubl:" + entityId + ":" + sha, Optional.ofNullable(inv.text("ID"))
                .orElse("invoice") + ".xml", "application/xml", xml);
        UUID actor = user.userId();
        if (inv.text("UUID") != null && rows.find(entityId, "RECEIVED", inv.text("UUID")).isPresent()) {
            throw DomainException.conflict("duplicate_document", "A document with this UUID is already stored.");
        }
        UUID id = rows.insert(new EInvoiceRows.NewRow(entityId, "RECEIVED", "KSA", "UPLOAD", "UBL_2_1",
                inv.text("UUID"), null, null, inv.text("ID"), documentType, "UBL-2.1", null,
                Optional.ofNullable(sellerVat).orElse(""), Optional.ofNullable(sellerName).orElse(""), buyerVat,
                buyer == null ? null : buyer.text("PartyLegalEntity", "RegistrationName"),
                vendor == null ? null : vendor.id(), issueDate == null ? clock.today() : issueDate, clock.instant(),
                currency == null ? entity.functionalCurrency() : currency, netMinor, vatMinor, netMinor + vatMinor,
                lineJson, document, referenced, null, null, rawId, null, actor, typeCode, subtype, consignment,
                qrText != null && qrText.length() <= 1000 ? qrText : null, qr.map(this::fields).orElse(null),
                checks.stream().map(Check::json).toList(), status, sha), clock.instant())
                .orElseThrow(() -> DomainException.conflict("duplicate_document",
                        "A document with this UUID is already stored."));
        boolean draft = !"INVALID".equals(status);
        if (draft) {
            jobs.enqueue(TaxJobs.PAYABLES_CREATE_DRAFT_BILL, new ReceivedDocumentParsed(entityId, id, "UBL_2_1",
                    documentType, status, vendor == null ? null : vendor.id(), sellerVat, sellerName, inv.text("ID"),
                    issueDate, currency, document));
        }
        audit.record("einvoice.ubl_received", "e_invoice_document", id.toString(),
                "UBL invoice " + inv.text("ID") + " received: " + status,
                VatReturns.mapOf("internalId", inv.text("ID"), "evidenceStatus", status, "sha256", sha));
        return new Result(id, null, status, draft);
    }

    // ------------------------------------------------------------------------------------------------------- QR

    @Transactional
    public Result checkQr(UUID entityId, UUID billId, String qrText) {
        LegalEntity entity = ksaEntity(entityId);
        if (billId == null || qrText == null || qrText.isBlank() || qrText.length() > 1000) {
            throw DomainException.badRequest("validation_failed", "billId and qrText (1 to 1000 characters) are "
                    + "required.");
        }
        String text = qrText.strip();
        List<Map<String, Object>> bills = jdbc.sql("""
                        select id, kind, supplier_party_id, party_id, vendor_invoice_number, bill_date, currency,
                               total_minor, vat_minor
                        from payables.v_bill where id = :id and entity_id = :e
                        """)
                .param("id", billId).param("e", entityId).query().listOfRows();
        if (bills.isEmpty()) {
            throw new DomainException("bill_not_found", "No such bill.", HttpStatus.NOT_FOUND);
        }
        Map<String, Object> bill = bills.getFirst();
        Optional<UUID> duplicate = jdbc.sql("""
                        select id from tax.e_invoice_document
                        where entity_id = :e and source_format = 'QR_TLV' and bill_id = :b and qr_text = :q
                        """)
                .param("e", entityId).param("b", billId).param("q", text).query(UUID.class).optional();
        if (duplicate.isPresent()) {
            String status = jdbc.sql("select evidence_status from tax.e_invoice_document where id = :id")
                    .param("id", duplicate.get()).query(String.class).single();
            return new Result(duplicate.get(), duplicate.get(), status, false);
        }
        UUID supplierId = (UUID) Optional.ofNullable(bill.get("supplier_party_id")).orElse(bill.get("party_id"));
        Party supplier = supplierId == null ? null : parties.find(supplierId).orElse(null);
        long total = ((Number) bill.get("total_minor")).longValue();
        long vat = ((Number) bill.get("vat_minor")).longValue();
        LocalDate billDate = ((java.sql.Date) bill.get("bill_date")).toLocalDate();
        String currency = (String) bill.get("currency");
        Optional<QrTlv.Decoded> qr = QrTlv.decode(text);
        List<Check> checks = new ArrayList<>();
        String sellerVat = qr.map(q -> q.tag(2)).orElse(null);
        if (qr.isEmpty()) {
            checks.add(na("SELLER_VAT_FORMAT"));
            checks.add(check("QR_DECODES", false, "Base64 TLV with tags 1-5", "not decodable", "INVALID"));
            for (String c : List.of("QR_SELLER_MATCHES_VENDOR", "QR_TOTAL_MATCHES_BILL", "QR_VAT_MATCHES_BILL",
                    "QR_DATE_MATCHES_BILL", "QR_SELLER_NAME", "PHASE2_FIELDS_PRESENT")) {
                checks.add(na(c));
            }
        } else {
            QrTlv.Decoded q = qr.get();
            checks.add(check("SELLER_VAT_FORMAT", sellerVat != null && KSA_VAT.matcher(sellerVat).matches(),
                    "15 digits starting and ending with 3", sellerVat, "INVALID"));
            checks.add(check("QR_DECODES", true, "Base64 TLV with tags 1-5", "decoded", "INVALID"));
            String supplierVat = supplier == null ? null : supplier.taxId();
            checks.add(check("QR_SELLER_MATCHES_VENDOR", Objects.equals(EInvoiceRows.taxKey(supplierVat),
                    EInvoiceRows.taxKey(sellerVat)), supplierVat, sellerVat, "MISMATCH"));
            checks.add(check("QR_TOTAL_MATCHES_BILL", minorEq(q.tag(4), total), money(total), q.tag(4),
                    "MISMATCH"));
            checks.add(check("QR_VAT_MATCHES_BILL", minorEq(q.tag(5), vat), money(vat), q.tag(5), "MISMATCH"));
            checks.add(check("QR_DATE_MATCHES_BILL", q.date().equals(Optional.of(billDate)), billDate.toString(),
                    q.date().map(LocalDate::toString).orElse(q.tag(3)), "MISMATCH"));
            String name = ArabicText.normalizeForMatch(q.tag(1));
            boolean nameOk = supplier != null && (Objects.equals(name, ArabicText.normalizeForMatch(supplier.nameEn()))
                    || Objects.equals(name, ArabicText.normalizeForMatch(supplier.nameAr())));
            checks.add(check("QR_SELLER_NAME", nameOk, supplier == null ? null : supplier.nameEn(), q.tag(1),
                    "WARN"));
            checks.add(phase2(qr, null));
        }
        String status = status(checks);
        long qrTotal = qr.map(q -> toMinor(q.tag(4))).orElse(0L);
        long qrVat = qr.map(q -> toMinor(q.tag(5))).orElse(0L);
        String kind = (String) bill.get("kind");
        String documentType = "CREDIT_NOTE".equals(kind) || "DEBIT_NOTE".equals(kind) ? kind : "INVOICE";
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        String sha = sha256(bytes);
        UUID rawId = rows.storeRaw(entityId, "qr:" + billId + ":" + sha, "qr-" + bill.get("vendor_invoice_number")
                + ".txt", "text/plain", bytes);
        String entityVat = entity.settings() == null ? null : entity.settings().path("vatNumber").asString(null);
        UUID id = rows.insert(new EInvoiceRows.NewRow(entityId, "RECEIVED", "KSA", "UPLOAD", "QR_TLV", null, null,
                null, (String) bill.get("vendor_invoice_number"), documentType, "TLV", null,
                qr.map(q -> q.tag(2)).orElse(""), qr.map(q -> q.tag(1)).orElse(""), entityVat, entity.nameEn(),
                supplierId, qr.flatMap(QrTlv.Decoded::date).orElse(billDate), clock.instant(), currency,
                qrTotal - qrVat, qrVat, qrTotal, null, null, null, null, null, rawId, billId, user.userId(), null, null,
                null, text, qr.map(this::fields).orElse(null), checks.stream().map(Check::json).toList(), status, sha),
                clock.instant()).orElseThrow();
        audit.record("einvoice.qr_checked", "e_invoice_document", id.toString(),
                "QR of bill " + bill.get("vendor_invoice_number") + " checked: " + status,
                Map.of("billId", billId, "evidenceStatus", status));
        return new Result(id, null, status, false);
    }

    // --------------------------------------------------------------------------------------------------- helpers

    private LegalEntity ksaEntity(UUID entityId) {
        LegalEntity entity = entities.find(entityId).orElseThrow(() -> DomainException.notFound("Entity", entityId));
        if (!"KSA".equals(entity.countryPack())) {
            throw DomainException.badRequest("validation_failed",
                    "KSA e-invoice evidence needs an entity of the KSA country pack.");
        }
        return entity;
    }

    private Map<String, Object> fields(QrTlv.Decoded q) {
        Map<String, Object> m = new LinkedHashMap<>();
        q.text().forEach((k, v) -> m.put(Integer.toString(k), v));
        m.put("presentTags", q.presentTags());
        return m;
    }

    private static Check phase2(Optional<QrTlv.Decoded> qr, String subtype) {
        if (qr.isEmpty()) {
            return na("PHASE2_FIELDS_PRESENT");
        }
        List<Integer> tags = qr.get().presentTags();
        boolean simplified = subtype != null && subtype.startsWith("02");
        boolean all = tags.contains(6) && tags.contains(7) && tags.contains(8) && (!simplified || tags.contains(9));
        return new Check("PHASE2_FIELDS_PRESENT", all ? "PASS" : "NOT_APPLICABLE", simplified ? "tags 6-9"
                : "tags 6-8", tags.stream().filter(t -> t > 5).map(String::valueOf).toList().toString(), "NONE");
    }

    static String status(List<Check> checks) {
        boolean invalid = false;
        boolean mismatch = false;
        boolean warn = false;
        for (Check c : checks) {
            if (!"FAIL".equals(c.outcome()) && !"WARN".equals(c.outcome())) {
                continue;
            }
            switch (c.severity()) {
                case "INVALID" -> invalid = true;
                case "MISMATCH" -> mismatch = true;
                case "WARN" -> warn = true;
                default -> {
                }
            }
        }
        return invalid ? "INVALID" : mismatch ? "MISMATCH" : warn ? "VALID_WITH_WARNINGS" : "VALID";
    }

    private static Check check(String code, boolean pass, String expected, String actual, String severity) {
        String outcome = pass ? "PASS" : "WARN".equals(severity) ? "WARN" : "FAIL";
        return new Check(code, outcome, expected, actual, severity);
    }

    private static Check na(String code) {
        return new Check(code, "NOT_APPLICABLE", null, null, "NONE");
    }

    private static int scaleOf(String currency) {
        try {
            return Currencies.minorUnits(currency);
        } catch (IllegalArgumentException e) {
            return 2;
        }
    }

    private static String firstBadScale(UblParser.Node node, int scale) {
        if (node.attributes().containsKey("currencyID")) {
            BigDecimal v = dec(node.text().toString());
            if (v == null || v.stripTrailingZeros().scale() > scale) {
                return node.name() + "=" + node.text().toString().strip();
            }
        }
        for (UblParser.Node c : node.children()) {
            String bad = firstBadScale(c, scale);
            if (bad != null) {
                return bad;
            }
        }
        return null;
    }

    private static BigDecimal amount(UblParser.Node node, String child) {
        return node == null ? null : dec(node.text(child));
    }

    private static BigDecimal dec(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(v.strip());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean decEq(String text, BigDecimal value) {
        BigDecimal d = dec(text);
        return d != null && value != null && d.compareTo(value) == 0;
    }

    private static boolean minorEq(String text, long minor) {
        BigDecimal d = dec(text);
        return d != null && d.movePointRight(2).compareTo(BigDecimal.valueOf(minor)) == 0;
    }

    private static long toMinor(String text) {
        BigDecimal d = dec(text);
        return d == null ? 0 : d.setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValue();
    }

    private static long minor(BigDecimal v) {
        return v == null ? 0 : v.setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValue();
    }

    private static String money(long minor) {
        return BigDecimal.valueOf(minor, 2).toPlainString();
    }

    private static String str(BigDecimal v) {
        return v == null ? null : v.toPlainString();
    }

    private static LocalDate parseDate(String v) {
        try {
            return v == null ? null : LocalDate.parse(v);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static ReceivedDocument.Party party(UblParser.Node p) {
        if (p == null) {
            return null;
        }
        return new ReceivedDocument.Party(p.text("PartyLegalEntity", "RegistrationName"),
                p.text("PartyTaxScheme", "CompanyID"), p.text("PartyIdentification", "ID"),
                p.text("PostalAddress", "CityName"), p.text("PostalAddress", "Country", "IdentificationCode"));
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
