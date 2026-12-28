package app.mizan.reporting.internal;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.reporting.ExportBatch;
import app.mizan.reporting.ExportScope;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Unit tests of the R2 reporting helpers: the Zoho template, the report-line catalog against the charts, labels. */
class ReportingR2UnitTest {

    static final JsonMapper JSON = JsonMapper.builder().build();

    static ExportBatch.Posting posting(String account, String ccy, long txn, long functional) {
        return new ExportBatch.Posting(UUID.randomUUID(), "JV-2026-000001", LocalDate.of(2026, 11, 30), "Rent",
                1, account, "Name " + account, "memo", "Delta Packaging", ccy, txn, functional);
    }

    @Test
    void zohoTemplateWritesOneLinePerPostingWithTwoDecimalsAndTheAccountMap() {
        ZohoBooksJournalTemplate template = new ZohoBooksJournalTemplate();
        assertThat(template.header()).containsExactly("Journal Date", "Reference Number", "Notes", "Journal Type",
                "Currency", "Exchange Rate", "Account", "Description", "Contact Name", "Debit", "Credit");
        ExportBatch batch = new ExportBatch(UUID.randomUUID(), "EG01", "2026-11", "c1", ExportScope.FULL, "EGP",
                Map.of("6220", "Rent Expense"),
                List.of(posting("6220", "EGP", 10_000, 10_000), posting("2410", "EGP", -10_000, -10_000),
                        posting("1130", "USD", 1_000, 50_000)));
        List<String> rows = template.rows(batch);
        assertThat(rows).hasSize(3);
        assertThat(rows.get(0)).isEqualTo("2026-11-30,JV-2026-000001,Rent,both,EGP,1.000000,Rent Expense,memo,"
                + "Delta Packaging,100.00,0.00\r\n");
        assertThat(rows.get(1)).contains(",Name 2410,").endsWith(",0.00,100.00\r\n");
        assertThat(rows.get(2)).contains(",USD,50.000000,").contains(",10.00,0.00");
        assertThat(template.fileName(batch)).isEqualTo("zoho-journals-EG01-2026-11-full-c1.csv");
    }

    @Test
    void everyPostableChartAccountHasACatalogLine() throws Exception {
        FinancialStatements.Catalog catalog = FinancialStatements.loadCatalog(JSON);
        Set<String> lines = new HashSet<>();
        catalog.lines().forEach(l -> lines.add(l.code()));
        Set<String> sections = new HashSet<>();
        catalog.sections().forEach(s -> sections.add(s.code()));
        catalog.lines().forEach(l -> assertThat(sections).contains(l.section()));
        for (String chart : List.of("ledger/chart-eg.json", "ledger/chart-ksa.json")) {
            try (InputStream in = new ClassPathResource(chart).getInputStream()) {
                JsonNode root = JSON.readTree(in);
                for (JsonNode account : root.get("accounts")) {
                    if (account.get("postable").asBoolean()) {
                        assertThat(account.get("reportLine").isNull()).as(chart + " " + account.get("code"))
                                .isFalse();
                        assertThat(lines).as(chart + " " + account.get("code"))
                                .contains(account.get("reportLine").asString());
                    }
                }
            }
        }
        assertThat(FinancialStatements.fallbackLine("ASSET")).isEqualTo("BS.CA.OTHER");
        assertThat(FinancialStatements.fallbackLine("EXPENSE")).isEqualTo("PL.OPEX.GENERAL");
    }

    @Test
    void partyStatementLabelsFollowThePrefixAndDirection() {
        assertThat(PartyStatements.label("BILL", -100)[0]).isEqualTo("BILL");
        assertThat(PartyStatements.label("BILL", 100)[0]).isEqualTo("PAYMENT");
        assertThat(PartyStatements.label("ADV", 100)[0]).isEqualTo("ADVANCE");
        assertThat(DailyFlashes.money(123_456, "EGP")).isEqualTo("1234.56 EGP");
    }
}
