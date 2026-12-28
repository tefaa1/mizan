package app.mizan.reporting.internal;

import app.mizan.platform.money.Currencies;
import app.mizan.platform.text.CsvSafe;
import app.mizan.reporting.ExportBatch;
import app.mizan.reporting.ExportScope;
import app.mizan.reporting.ExportTarget;
import app.mizan.reporting.ExportTemplate;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Zoho Books manual-journal import CSV (r2b 11.8): one line per posting, amounts in the transaction currency with two
 * decimals, UTF-8 with BOM (added by the caller). The column set must be verified per client against Zoho Books'
 * current manual-journal import template before an import.
 */
@Component
public class ZohoBooksJournalTemplate implements ExportTemplate {

    static final List<String> COLUMNS = List.of("Journal Date", "Reference Number", "Notes", "Journal Type",
            "Currency", "Exchange Rate", "Account", "Description", "Contact Name", "Debit", "Credit");

    @Override
    public ExportTarget target() {
        return ExportTarget.ZOHO_BOOKS_JOURNAL_CSV;
    }

    @Override
    public boolean supportsScope(ExportScope scope) {
        return true;
    }

    @Override
    public List<String> header() {
        return COLUMNS;
    }

    @Override
    public List<String> rows(ExportBatch batch) {
        List<String> rows = new ArrayList<>(batch.postings().size());
        for (ExportBatch.Posting p : batch.postings()) {
            long txn = p.txnAmountMinor();
            String account = batch.accountMap().getOrDefault(p.accountCode(), p.accountNameEn());
            rows.add(CsvSafe.row(CsvSafe.date(p.journalDate()), CsvSafe.text(p.journalNumber()),
                    CsvSafe.text(p.journalDescription()), CsvSafe.text("both"), CsvSafe.text(p.txnCurrency()),
                    CsvSafe.decimal(exchangeRate(p, batch.functionalCurrency())), CsvSafe.text(account),
                    CsvSafe.text(p.memo()), CsvSafe.text(p.partyName()), twoDecimals(Math.max(txn, 0), p.txnCurrency()),
                    twoDecimals(Math.max(-txn, 0), p.txnCurrency())));
        }
        return rows;
    }

    @Override
    public String fileName(ExportBatch batch) {
        return "zoho-journals-" + batch.entityCode() + "-" + batch.periodCode() + "-" + batch.scope().name().toLowerCase()
                + "-" + batch.version() + ".csv";
    }

    static String twoDecimals(long minor, String currency) {
        return CsvSafe.decimal(BigDecimal.valueOf(minor, Currencies.minorUnits(currency))
                .setScale(2, RoundingMode.HALF_EVEN));
    }

    /** Functional units per transaction unit (1 for the functional currency). */
    static BigDecimal exchangeRate(ExportBatch.Posting p, String functionalCurrency) {
        if (p.txnCurrency().equals(functionalCurrency) || p.txnAmountMinor() == 0) {
            return BigDecimal.ONE.setScale(6, RoundingMode.HALF_EVEN);
        }
        BigDecimal functional = BigDecimal.valueOf(Math.abs(p.functionalAmountMinor()),
                Currencies.minorUnits(functionalCurrency));
        BigDecimal txn = BigDecimal.valueOf(Math.abs(p.txnAmountMinor()), Currencies.minorUnits(p.txnCurrency()));
        return functional.divide(txn, 6, RoundingMode.HALF_EVEN);
    }
}
