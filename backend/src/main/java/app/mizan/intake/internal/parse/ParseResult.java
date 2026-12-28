package app.mizan.intake.internal.parse;

import app.mizan.intake.CanonicalLine;
import app.mizan.intake.internal.template.DeclaredTotal;
import app.mizan.intake.web.ImportFileDtos.RowErrorView;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What a template read from a file: the canonical lines with their source rows, the statement values, the declared
 * totals, every row error and the warnings. Nothing is stored; the pipeline and the mapper preview both use it.
 */
public record ParseResult(List<ParsedLine> lines, StatementValues values, Map<DeclaredTotal, Long> declared,
        List<RowErrorView> errors, List<String> warnings) {

    public ParseResult {
        lines = List.copyOf(lines);
        declared = Map.copyOf(declared);
        errors = List.copyOf(errors);
        warnings = List.copyOf(warnings);
        Objects.requireNonNull(values, "values");
    }

    public boolean hasErrors() {
        return !errors.isEmpty();
    }

    public List<CanonicalLine> canonicalLines() {
        return lines.stream().map(ParsedLine::line).toList();
    }

    /** A line and the row it came from (CSV record, sheet row, MT940 {@code :61:} ordinal). */
    public record ParsedLine(CanonicalLine line, int sourceRow) {
    }

    /**
     * Statement-level values, read or derived (docs/spec/intake.md 6.6); null when unknown.
     *
     * @param counterpartyCode the COUNTERPARTY_CODE the file names, if any
     */
    public record StatementValues(String statementRef, LocalDate statementDate, LocalDate periodStart,
            LocalDate periodEnd, String accountRef, String currency, Long openingBalanceMinor,
            Long closingBalanceMinor, String counterpartyCode) {
    }

    /**
     * What the parser needs besides the template and the bytes.
     *
     * @param fileName           the upload's name (FILE_NAME value sources)
     * @param functionalCurrency the entity's currency (when neither the template nor the file names one)
     * @param openingPeriodEnd   the entity's {@code opening_period_end} (ENTITY_OPENING_DATE), may be null
     */
    public record Context(String fileName, String functionalCurrency, LocalDate openingPeriodEnd) {
    }
}
