package app.mizan.reporting.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.platform.text.CsvSafe;
import app.mizan.platform.web.DomainException;
import app.mizan.reporting.AgingBucket;
import app.mizan.reporting.WaterfallBand;
import app.mizan.reporting.WaterfallReport;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Pure helpers of reporting: aging buckets, document types, the feed cursor, the waterfall assembly and the CSV. */
class ReportingHelpersTest {

    @Test
    void agingBucketsFollowTheBusinessDayEdges() {
        assertThat(AgingBuckets.indexOf(0)).isZero();
        assertThat(AgingBuckets.indexOf(7)).isZero();
        assertThat(AgingBuckets.indexOf(8)).isEqualTo(1);
        assertThat(AgingBuckets.indexOf(14)).isEqualTo(1);
        assertThat(AgingBuckets.indexOf(15)).isEqualTo(2);
        assertThat(AgingBuckets.indexOf(30)).isEqualTo(2);
        assertThat(AgingBuckets.indexOf(31)).isEqualTo(3);
        assertThat(AgingBuckets.indexOf(-3)).isZero();

        List<AgingBucket> buckets = AgingBuckets.of(new long[] {100, 200, 300, 400}, new long[] {1, 2, 3, 4});
        assertThat(buckets).extracting(AgingBucket::key).containsExactly("0-7", "8-14", "15-30", "30-plus");
        assertThat(buckets).extracting(AgingBucket::amountMinor).containsExactly(100L, 200L, 300L, 400L);
        assertThat(buckets.get(3).toBd()).isNull();
        assertThat(AgingBuckets.empty()).allSatisfy(b -> assertThat(b.amountMinor()).isZero());
    }

    @Test
    void documentTypesFollowTheEventType() {
        assertThat(DocumentTypes.of("OrderDelivered", false, 100)).isEqualTo(DocumentTypes.DELIVERY);
        assertThat(DocumentTypes.of("ExchangeDelivered", false, 100)).isEqualTo(DocumentTypes.EXCHANGE);
        assertThat(DocumentTypes.of("ReturnPickupRefundPaidByCourier", false, -100))
                .isEqualTo(DocumentTypes.RETURN_PICKUP);
        assertThat(DocumentTypes.of("RemittanceVerified", false, -100)).isEqualTo(DocumentTypes.REMITTANCE);
        assertThat(DocumentTypes.of("BankLineMatched", false, -100)).isEqualTo(DocumentTypes.BANK_RECEIPT);
        assertThat(DocumentTypes.of("BankLineMatched", false, 100)).isEqualTo(DocumentTypes.BANK_PAYMENT);
        assertThat(DocumentTypes.of("BankLineMatched", true, 100)).isEqualTo(DocumentTypes.BANK_REVERSAL);
        assertThat(DocumentTypes.of("GoLiveApproved", false, 100)).isEqualTo(DocumentTypes.OPENING);
        assertThat(DocumentTypes.of("Something", false, 1)).isEqualTo(DocumentTypes.OTHER);
        assertThat(DocumentTypes.of(null, false, 1)).isEqualTo(DocumentTypes.OTHER);
        for (DocumentTypes type : DocumentTypes.values()) {
            assertThat(type.labelEn()).isNotBlank();
            assertThat(type.labelAr()).isNotBlank();
        }
    }

    @Test
    void feedCursorRoundTripsAndRejectsGarbage() {
        FeedCursor cursor = new FeedCursor(Instant.parse("2026-11-03T08:15:30.123456Z"),
                UUID.fromString("01890000-0000-7000-8000-000000000042"));
        assertThat(FeedCursor.decode(cursor.encode())).isEqualTo(cursor);
        assertThat(cursor.encode()).matches("^[A-Za-z0-9_-]+$");
        assertThat(FeedCursor.decode(null)).isNull();
        assertThat(FeedCursor.decode(" ")).isNull();
        for (String bad : List.of("not-a-cursor", "@@@", "MjAyNg")) {
            assertThatThrownBy(() -> FeedCursor.decode(bad))
                    .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo("invalid_cursor"));
        }
    }

    @Test
    void waterfallAssemblyKeepsTheBandOrderAndChecksTheSum() {
        List<WaterfallAssembler.Row> rows = List.of(
                new WaterfallAssembler.Row(0, "total", "TOTAL", 1000),
                new WaterfallAssembler.Row(10, "brought-forward", "COMPONENT", 0),
                new WaterfallAssembler.Row(12, "collected", "COMPONENT", 950),
                new WaterfallAssembler.Row(13, "exchanges", "COMPONENT", 80),
                new WaterfallAssembler.Row(14, "return-pickups", "COMPONENT", -30),
                new WaterfallAssembler.Row(20, "exchanges", "BAND", 80),
                new WaterfallAssembler.Row(21, "return-pickups", "BAND", -30),
                new WaterfallAssembler.Row(22, "exchange-netting", "BAND", -50),
                new WaterfallAssembler.Row(23, "fees", "BAND", 100),
                new WaterfallAssembler.Row(24, "banked", "BAND", 700),
                new WaterfallAssembler.Row(25, "recovered", "BAND", 0),
                new WaterfallAssembler.Row(26, "written-off", "BAND", 0),
                new WaterfallAssembler.Row(27, "unexplained", "BAND", 200),
                new WaterfallAssembler.Row(30, "remitted", "INFO", 900),
                new WaterfallAssembler.Row(31, "in-transit", "INFO", 120),
                new WaterfallAssembler.Row(32, "unclassified", "INFO", 0));
        WaterfallReport report = WaterfallAssembler.assemble("2026-11", LocalDate.of(2026, 11, 1),
                LocalDate.of(2026, 11, 30), "EGP", rows);
        assertThat(report.totalMinor()).isEqualTo(1000);
        assertThat(report.totalLabel()).isEqualTo("COD due");
        assertThat(report.bands()).extracting(WaterfallBand::key).containsExactly("exchanges", "return-pickups",
                "exchange-netting", "fees", "banked", "recovered", "written-off", "unexplained");
        assertThat(report.bands()).allSatisfy(b -> assertThat(b.label()).isNotBlank());
        assertThat(report.balanced()).isTrue();
        assertThat(report.remittedMinor()).isEqualTo(900);
        assertThat(report.inTransitMinor()).isEqualTo(120);
        assertThat(report.band("unexplained")).isEqualTo(200);

        List<WaterfallAssembler.Row> broken = new java.util.ArrayList<>(rows);
        broken.set(0, new WaterfallAssembler.Row(0, "total", "TOTAL", 1001));
        assertThat(WaterfallAssembler.assemble(null, null, LocalDate.of(2026, 12, 2), "EGP", broken).balanced())
                .isFalse();
    }

    @Test
    void exportCsvNeutralizesFormulasAndKeepsNumbersPlain() {
        String csv = ExportCsv.render("2026-11", "EGP", List.of(
                new ExportCsv.Row(LocalDate.of(2026, 11, 3), "1200", "=HYPERLINK(\"http://x\")", "SHIPMENT", 16000,
                        0, 3),
                new ExportCsv.Row(LocalDate.of(2026, 11, 3), "4100", "+Sales", "", 0, 16000, 3),
                new ExportCsv.Row(LocalDate.of(2026, 11, 4), "1200", "@cmd", "SHIPMENT", 0, 27900, 1)));
        String[] lines = csv.split("\r\n");
        assertThat(lines[0]).startsWith("period,journal_date,account_code");
        assertThat(lines).hasSize(4);
        assertThat(csv).doesNotStartWith(CsvSafe.BOM);
        for (int i = 1; i < lines.length; i++) {
            for (String cell : lines[i].split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)", -1)) {
                assertThat(CsvSafe.isFormulaSafe(cell, true)).as(cell).isTrue();
            }
        }
        assertThat(lines[3]).contains("-279.00");
        assertThat(lines[1]).contains("160.00");
    }
}
