package app.mizan.tax.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.platform.web.DomainException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** ETA document parsing, QR TLV, the XXE-safe UBL reader, canonical snapshots and order references (no Spring). */
public class TaxParsersTest {

    static final JsonMapper JSON = JsonMapper.builder().build();

    public static JsonNode etaInvoice() {
        return JSON.readTree("""
                {"uuid": "ETA-UUID-1187", "submissionUUID": "SUB-1", "longId": "LONG-1", "internalID": "DP-INV-2026-1187",
                 "documentType": "I", "documentTypeVersion": "1.0", "status": "Valid",
                 "dateTimeIssued": "2026-11-30T22:30:00Z", "dateTimeReceived": "2026-12-01T08:00:00Z",
                 "issuer": {"id": "100200300", "name": "Delta Packaging", "type": "B"},
                 "receiver": {"id": "200100100", "name": "Souq Bazaar", "type": "B"},
                 "invoiceLines": [
                   {"description": "Kraft mailer boxes", "itemCode": "EG-KMB", "unitType": "EA", "quantity": 2000,
                    "unitValue": {"currencySold": "EGP", "amountEGP": 9.50}, "salesTotal": 19000, "netTotal": 19000,
                    "taxableItems": [{"taxType": "T1", "amount": 2660, "rate": 14}]},
                   {"description": "Printed tissue", "itemCode": "EG-PT", "unitType": "EA", "quantity": 5000,
                    "unitValue": {"currencySold": "EGP", "amountEGP": 1.2}, "netTotal": 6000,
                    "taxableItems": [{"taxType": "T1", "amount": 840, "rate": 14}]},
                   {"description": "Shrink sleeves", "itemCode": "EG-SS", "unitType": "EA", "quantity": 4000,
                    "unitValue": {"currencySold": "EGP", "amountEGP": 0.85}, "netTotal": 3400.00001,
                    "taxableItems": [{"taxType": "T1", "amount": 476, "rate": 14}]}],
                 "totalSalesAmount": 28400, "totalDiscountAmount": 0, "netAmount": 28400,
                 "taxTotals": [{"taxType": "T1", "amount": 3976}], "totalAmount": 32376}
                """);
    }

    @Test
    void parsesAnEtaInvoiceIntoTheCanonicalRecord() {
        EtaDocumentParser.Parsed p = EtaDocumentParser.parse(etaInvoice());
        assertThat(p.documentType()).isEqualTo("INVOICE");
        assertThat(p.status()).isEqualTo("VALID");
        assertThat(p.issuedOn()).hasToString("2026-12-01"); // 22:30 UTC is 00:30 in Cairo
        assertThat(p.netMinor()).isEqualTo(2_840_000);
        assertThat(p.vatMinor()).isEqualTo(397_600);
        assertThat(p.totalMinor()).isEqualTo(3_237_600);
        assertThat(p.lines()).hasSize(3);
        assertThat(p.lines().getFirst().taxCode()).isEqualTo("EG-VAT-14");
        assertThat(p.lines().getFirst().unitPriceMinor()).isEqualTo(950);
        assertThat(p.lines().get(2).netMinor()).isEqualTo(340_000);
        assertThat(p.document().sourceFormat()).isEqualTo("ETA_JSON");
        assertThat(p.document().seller().vatNumber()).isEqualTo("100200300");
        assertThat(p.document().lines().get(1).vatRateBp()).isEqualTo(1400);
        assertThat(EtaDocumentParser.status("Submitted")).isEmpty();
        assertThat(EtaDocumentParser.documentType("C")).isEqualTo("CREDIT_NOTE");
        assertThat(EtaDocumentParser.taxCode(java.math.BigDecimal.TEN)).isEqualTo("EG-VAT-10-PRO");
    }

    @Test
    void decodesQrTlvAndRefusesBrokenPayloads() {
        String qr = QrTlv.encode("شركة البحر الأحمر", "300000000000003", "2026-11-29T10:15:00Z", "6267.50", "817.50");
        QrTlv.Decoded d = QrTlv.decode(qr).orElseThrow();
        assertThat(d.tag(1)).isEqualTo("شركة البحر الأحمر");
        assertThat(d.tag(4)).isEqualTo("6267.50");
        assertThat(d.date()).hasValue(java.time.LocalDate.of(2026, 11, 29));
        assertThat(d.presentTags()).containsExactly(1, 2, 3, 4, 5);
        assertThat(QrTlv.decode(qr.replace("=", ""))).isPresent(); // padding optional
        assertThat(QrTlv.decode("not base64 !")).isEmpty();
        assertThat(QrTlv.decode(java.util.Base64.getEncoder().encodeToString(new byte[] {1, 5, 65}))).isEmpty();
        // late evening UTC is the next day in Riyadh
        assertThat(QrTlv.decode(QrTlv.encode("a", "b", "2026-11-29T22:00:00Z", "1", "0")).orElseThrow().date())
                .hasValue(java.time.LocalDate.of(2026, 11, 30));
    }

    @Test
    void ublReaderRefusesDoctypesAndNonInvoices() {
        String xxe = """
                <?xml version="1.0"?>
                <!DOCTYPE Invoice [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
                <Invoice xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"><ID>&xxe;</ID></Invoice>
                """;
        assertThatThrownBy(() -> UblParser.parse(xxe.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(DomainException.class).hasFieldOrPropertyWithValue("code", "xml_doctype_forbidden");
        assertThatThrownBy(() -> UblParser.parse("<CreditNote xmlns=\"x\"/>".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(DomainException.class).hasFieldOrPropertyWithValue("code", "not_a_ubl_invoice");
        assertThatThrownBy(() -> UblParser.parse("<Invoice".getBytes(StandardCharsets.UTF_8)))
                .hasFieldOrPropertyWithValue("code", "not_a_ubl_invoice");
        String deep = "<Invoice xmlns=\"urn:oasis:names:specification:ubl:schema:xsd:Invoice-2\">"
                + "<a>".repeat(70) + "</a>".repeat(70) + "</Invoice>";
        assertThatThrownBy(() -> UblParser.parse(deep.getBytes(StandardCharsets.UTF_8)))
                .hasFieldOrPropertyWithValue("code", "not_a_ubl_invoice");
        UblParser.Node ok = UblParser.parse(KsaFixtures.ubl("RSF-INV-2026-1187", "5450.00", true)
                .getBytes(StandardCharsets.UTF_8));
        assertThat(ok.text("ID")).isEqualTo("RSF-INV-2026-1187");
        assertThat(ok.text("AccountingSupplierParty", "Party", "PartyTaxScheme", "CompanyID"))
                .isEqualTo("300000000000003");
    }

    @Test
    void canonicalJsonSortsKeysAtEveryLevel() {
        JsonNode a = JSON.readTree("{\"b\": 1, \"a\": {\"y\": [2, {\"d\": 1, \"c\": \"x\"}], \"x\": null}}");
        JsonNode b = JSON.readTree("{\"a\": {\"x\": null, \"y\": [2, {\"c\": \"x\", \"d\": 1}]}, \"b\": 1}");
        assertThat(CanonicalJson.write(JSON, a)).isEqualTo("{\"a\":{\"x\":null,\"y\":[2,{\"c\":\"x\",\"d\":1}]},\"b\":1}");
        assertThat(CanonicalJson.sha256(CanonicalJson.write(JSON, a)))
                .isEqualTo(CanonicalJson.sha256(CanonicalJson.write(JSON, b)));
    }

    @Test
    void orderReferencesNormalize() {
        assertThat(List.of("#SB7510", "SB7510", "٧٥١٠", "sb 7510", "#7510")).allSatisfy(r ->
                assertThat(OrderReferences.normalize(r)).isEqualTo("7510"));
        assertThat(OrderReferences.normalize(" ")).isNull();
    }

    @Test
    void evidenceStatusFollowsTheWorstFailedSeverity() {
        var pass = new KsaEvidence.Check("A", "PASS", null, null, "INVALID");
        var warn = new KsaEvidence.Check("B", "WARN", null, null, "WARN");
        var mismatch = new KsaEvidence.Check("C", "FAIL", null, null, "MISMATCH");
        var invalid = new KsaEvidence.Check("D", "FAIL", null, null, "INVALID");
        assertThat(KsaEvidence.status(List.of(pass))).isEqualTo("VALID");
        assertThat(KsaEvidence.status(List.of(pass, warn))).isEqualTo("VALID_WITH_WARNINGS");
        assertThat(KsaEvidence.status(List.of(warn, mismatch))).isEqualTo("MISMATCH");
        assertThat(KsaEvidence.status(List.of(mismatch, invalid))).isEqualTo("INVALID");
    }
}
