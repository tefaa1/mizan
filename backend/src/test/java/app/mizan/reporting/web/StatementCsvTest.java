package app.mizan.reporting.web;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.platform.text.CsvSafe;
import app.mizan.reporting.StatementOfAccount;
import app.mizan.reporting.StatementOfAccountLine;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The statement-of-account CSV: BOM, header, opening and closing rows, injection-safe cells. */
class StatementCsvTest {

    @Test
    void statementCsvIsSpreadsheetSafe() {
        StatementOfAccount statement = new StatementOfAccount(UUID.randomUUID(), "NILE", "Nile Express", "نايل",
                "Statement of account", "كشف حساب", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30),
                LocalDate.of(2026, 12, 2), "EGP", 10000, 12500, 5000, 2500, List.of(
                new StatementOfAccountLine(LocalDate.of(2026, 11, 3), "DELIVERY", "Delivery", "تسليم",
                        "NE7204107825", "=cmd|' /C calc'!A0", UUID.randomUUID(), "EG01-2026-000001",
                        "SHIPMENT:NE7204107825", 5000, 0, 15000),
                new StatementOfAccountLine(LocalDate.of(2026, 11, 9), "REMITTANCE", "Remittance", "كشف",
                        "NILE:NE-20261109", "-2+3", UUID.randomUUID(), null, "REMIT:NILE:NE-20261109", 0, 2500,
                        12500)), List.of());
        String csv = ReportsController.statementCsv(statement);
        assertThat(csv).startsWith(CsvSafe.BOM);
        String[] lines = csv.substring(1).split("\r\n");
        assertThat(lines).hasSize(5);
        assertThat(lines[0]).startsWith("date,document_type");
        assertThat(lines[1]).contains("OPENING_BALANCE").contains("100.00");
        assertThat(lines[4]).contains("CLOSING_BALANCE").contains("125.00");
        for (String line : lines) {
            for (String cell : line.split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)", -1)) {
                assertThat(CsvSafe.isFormulaSafe(cell, true)).as(cell).isTrue();
            }
        }
    }
}
