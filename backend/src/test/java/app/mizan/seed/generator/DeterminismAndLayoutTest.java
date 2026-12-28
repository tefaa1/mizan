package app.mizan.seed.generator;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.seed.generator.GeneratorFixtures.Rendered;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Byte-identical output per configuration, fixed document properties, the documented layouts and the webhooks. */
class DeterminismAndLayoutTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void theSameConfigurationGivesByteIdenticalFiles() {
        Rendered cached = GeneratorFixtures.get(false);
        Map<String, byte[]> again = WorldFiles.render(WorldGenerator.generate(GeneratorConfig.defaults()));
        assertThat(again.keySet()).containsExactlyElementsOf(cached.files().keySet());
        for (Map.Entry<String, byte[]> f : cached.files().entrySet()) {
            assertThat(WorldFiles.sha256(again.get(f.getKey()))).as(f.getKey())
                    .isEqualTo(WorldFiles.sha256(f.getValue()));
        }
        Map<String, byte[]> heldOut = GeneratorFixtures.get(true).files();
        assertThat(WorldFiles.sha256(heldOut.get(WorldFiles.LABELS)))
                .isNotEqualTo(WorldFiles.sha256(cached.files().get(WorldFiles.LABELS)));
    }

    @Test
    void xlsxFilesHaveFixedPropertiesAndEntryTimes() throws IOException {
        Rendered r = GeneratorFixtures.get(false);
        for (Map.Entry<String, byte[]> f : r.files().entrySet()) {
            if (!f.getKey().endsWith(".xlsx")) {
                continue;
            }
            try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(f.getValue()))) {
                ZipEntry e;
                int entries = 0;
                while ((e = zip.getNextEntry()) != null) {
                    entries++;
                    assertThat(e.getTimeLocal()).as(f.getKey() + " " + e.getName())
                            .isEqualTo(DeterministicZip.ENTRY_TIME);
                    if (e.getName().equals("docProps/core.xml")) {
                        String core = new String(zip.readAllBytes(), StandardCharsets.UTF_8);
                        assertThat(core).contains("T07:00:00Z</dcterms:created>")
                                .contains("T07:00:00Z</dcterms:modified>").contains("(fictional)");
                    }
                }
                assertThat(entries).isGreaterThan(5);
            }
        }
    }

    @Test
    void nileNewLayoutHasMergedHeadersSummarySheetAndArabicIndicText() throws IOException {
        byte[] bytes = GeneratorFixtures.get(false).files().get("nile-statement-2026-11-26.xlsx");
        try (XSSFWorkbook wb = GeneratorFixtures.xlsx(bytes)) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(2);
            assertThat(wb.getSheetName(0)).isEqualTo("تفاصيل الشحنات");
            assertThat(wb.getSheetName(1)).isEqualTo("ملخص");
            XSSFSheet data = wb.getSheetAt(0);
            assertThat(data.isRightToLeft()).isTrue();
            Set<String> merged = new HashSet<>();
            for (CellRangeAddress a : data.getMergedRegions()) {
                merged.add(a.formatAsString());
            }
            assertThat(merged).containsExactlyInAnyOrderElementsOf(StatementWriters.NILE_V2_MERGED_RANGES);
            assertThat(GeneratorFixtures.text(data.getRow(0), 1)).isEqualTo("بيانات الشحنة");
            assertThat(GeneratorFixtures.text(data.getRow(1), 1)).isEqualTo("رقم البوليصة");
            boolean negative = false;
            for (int r = 2; data.getRow(r) != null; r++) {
                Row row = data.getRow(r);
                assertThat(GeneratorFixtures.text(row, 3)).matches("\\d{2}/\\d{2}/2026");
                assertThat(GeneratorFixtures.text(row, 2)).matches("[٠-٩]+");
                for (int c = 5; c <= 11; c++) {
                    String amount = GeneratorFixtures.text(row, c);
                    assertThat(amount).matches("\\(?[٠-٩٬]+٫[٠-٩]{2}\\)?").doesNotContainPattern("[0-9]");
                    negative |= amount.startsWith("(");
                }
            }
            assertThat(negative).as("a negative net in parentheses").isTrue();
            Sheet summary = wb.getSheetAt(1);
            assertThat(GeneratorFixtures.text(summary.getRow(0), 0)).isEqualTo("رقم الكشف");
            assertThat(GeneratorFixtures.text(summary.getRow(7), 0)).isEqualTo("صافي المستحق");
        }
    }

    @Test
    void oldNileShipHubAndSwiftLayoutsMatchTheDocumentedHeaders() throws IOException {
        Rendered r = GeneratorFixtures.get(false);
        try (XSSFWorkbook wb = GeneratorFixtures.xlsx(r.files().get("nile-statement-2026-11-01.xlsx"))) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(1);
            XSSFSheet sh = wb.getSheet("كشف حساب");
            assertThat(sh.isRightToLeft()).isTrue();
            for (int i = 0; i < StatementWriters.NILE_V1_HEADER.size(); i++) {
                assertThat(GeneratorFixtures.text(sh.getRow(0), i)).isEqualTo(StatementWriters.NILE_V1_HEADER.get(i));
            }
            assertThat(sh.getRow(1).getCell(2).getCellStyle().getDataFormatString()).isEqualTo("dd/mm/yyyy");
            assertThat(sh.getRow(1).getCell(4).getCellStyle().getDataFormatString()).isEqualTo("#,##0.00");
        }
        try (XSSFWorkbook wb = GeneratorFixtures.xlsx(r.files().get("shiphub-statement-2026-11-08.xlsx"))) {
            Sheet sh = wb.getSheet("Statement");
            for (int i = 0; i < StatementWriters.SHIPHUB_HEADER.size(); i++) {
                assertThat(GeneratorFixtures.text(sh.getRow(7), i)).isEqualTo(StatementWriters.SHIPHUB_HEADER.get(i));
            }
            Set<String> carriers = new HashSet<>();
            for (int i = 8; !GeneratorFixtures.text(sh.getRow(i), 0).equals("TOTAL"); i++) {
                carriers.add(GeneratorFixtures.text(sh.getRow(i), 1));
            }
            assertThat(carriers).containsExactlyInAnyOrder("LOTUS", "CANAL");
        }
        String swift = new String(r.files().get("swift-statement-2026-10.csv"), StandardCharsets.UTF_8);
        assertThat(swift).startsWith(String.join(",", StatementWriters.SWIFT_HEADER) + "\r\n");
        assertThat(swift.lines().reduce((a, b) -> b).orElseThrow()).startsWith("TOTAL,,");
    }

    @Test
    void webhooksReplayInOrderWithUniqueIdsAndOrderedShipmentSequences() {
        byte[] bytes = GeneratorFixtures.get(false).files().get(WorldFiles.WEBHOOKS);
        List<String> lines = new String(bytes, StandardCharsets.UTF_8).lines().toList();
        assertThat(lines).hasSize(GeneratorFixtures.get(false).world().webhooks().size());
        Set<String> ids = new HashSet<>();
        Set<String> createdOrders = new HashSet<>();
        Set<String> fulfilledAwbs = new HashSet<>();
        Map<String, Integer> lastSequence = new HashMap<>();
        Instant previous = Instant.MIN;
        int seq = 0;
        Set<String> topics = new HashSet<>();
        for (String line : lines) {
            JsonNode e = JSON.readTree(line);
            assertThat(e.get("seq").asInt()).isEqualTo(++seq);
            assertThat(ids.add(e.get("providerEventId").asString())).isTrue();
            Instant at = Instant.parse(e.get("occurredAt").asString());
            assertThat(at).isAfterOrEqualTo(previous);
            previous = at;
            String topic = e.get("topic").asString();
            topics.add(topic);
            JsonNode body = e.get("body");
            switch (topic) {
                case "orders/create" -> createdOrders.add(body.get("name").asString());
                case "orders/updated", "orders/cancelled" ->
                        assertThat(createdOrders).contains(body.get("name").asString());
                case "fulfillments/create" -> {
                    assertThat(createdOrders).contains(body.get("name").asString().replaceAll("\\.\\d$", ""));
                    fulfilledAwbs.add(body.get("tracking_number").asString());
                }
                default -> {
                    String awb = body.get("awb").asString();
                    if (!body.path("kind").asString().equals("CASH_COLLECTION")) {
                        assertThat(fulfilledAwbs).as(awb).contains(awb);
                    }
                    int sequence = body.get("sequence").asInt();
                    assertThat(sequence).isGreaterThan(lastSequence.getOrDefault(awb, 0));
                    lastSequence.put(awb, sequence);
                }
            }
        }
        assertThat(topics).containsExactlyInAnyOrder("orders/create", "orders/updated", "orders/cancelled",
                "fulfillments/create", "shipments/status", "shipments/cod_changed");
    }

    @Test
    void generatorMainWritesEveryFile(@TempDir Path dir) throws IOException {
        GeneratorMain.main(new String[] {dir.toString()});
        Rendered r = GeneratorFixtures.get(false);
        for (Map.Entry<String, byte[]> f : r.files().entrySet()) {
            assertThat(Files.readAllBytes(dir.resolve(f.getKey()))).as(f.getKey()).isEqualTo(f.getValue());
        }
        JsonNode manifest = JSON.readTree(Files.readString(dir.resolve(WorldFiles.MANIFEST)));
        assertThat(manifest.get("files").size()).isEqualTo(r.files().size() - 1);
        for (JsonNode f : manifest.get("files")) {
            try {
                byte[] content = Files.readAllBytes(dir.resolve(f.get("name").asString()));
                assertThat(f.get("sha256").asString()).isEqualTo(WorldFiles.sha256(content));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
