package app.mizan.reporting.internal;

import app.mizan.platform.money.Currencies;
import app.mizan.platform.text.CsvSafe;
import java.time.LocalDate;
import java.util.List;

/**
 * The generic summarized-journal CSV (SPEC 5.8): a header and one row per (journal date, account, open-item key
 * prefix) of a period. Text goes through {@link CsvSafe#text} (formula-looking text is neutralized), amounts through
 * {@link CsvSafe#amount} (plain signed decimals). CRLF, no BOM: it is an import file for the system of record.
 */
public final class ExportCsv {

    public static final List<String> HEADER = List.of("period", "journal_date", "account_code", "account_name",
            "key_prefix", "debit", "credit", "net", "currency", "journal_count");

    /** One summarized row; amounts in minor units of the functional currency. */
    public record Row(LocalDate journalDate, String accountCode, String accountName, String keyPrefix, long debitMinor,
            long creditMinor, long journalCount) {

        public long netMinor() {
            return debitMinor - creditMinor;
        }
    }

    private ExportCsv() {
    }

    public static String render(String period, String currency, List<Row> rows) {
        int scale = Currencies.minorUnits(currency);
        StringBuilder csv = new StringBuilder();
        csv.append(CsvSafe.row(HEADER.stream().map(CsvSafe::text).toList()));
        for (Row row : rows) {
            csv.append(CsvSafe.row(
                    CsvSafe.text(period),
                    CsvSafe.date(row.journalDate()),
                    CsvSafe.text(row.accountCode()),
                    CsvSafe.text(row.accountName()),
                    CsvSafe.text(row.keyPrefix()),
                    CsvSafe.amount(row.debitMinor(), scale),
                    CsvSafe.amount(row.creditMinor(), scale),
                    CsvSafe.amount(row.netMinor(), scale),
                    CsvSafe.text(currency),
                    CsvSafe.integer(row.journalCount())));
        }
        return csv.toString();
    }
}
