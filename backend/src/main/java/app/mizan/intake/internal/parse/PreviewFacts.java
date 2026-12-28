package app.mizan.intake.internal.parse;

import app.mizan.intake.BankLine;
import app.mizan.intake.CanonicalLine;
import app.mizan.intake.RemittanceLine;
import app.mizan.intake.internal.read.CellRange;
import app.mizan.intake.internal.read.Columns;
import app.mizan.intake.internal.read.RawBook;
import app.mizan.intake.internal.read.RawSheet;
import app.mizan.intake.internal.template.TemplateDsl;
import app.mizan.intake.web.TemplateDtos.TemplateBindingView;
import app.mizan.platform.text.ArabicText;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Facts of a preview that do not depend on who wrote the template (r3.md 4.5, 4.6): the hash of the canonical lines and
 * the header cells each binding reads.
 */
public final class PreviewFacts {

    private PreviewFacts() {
    }

    /** SHA-256 over the canonical lines, sorted and joined with {@code \n}. */
    public static String canonicalLinesSha256(String statementRef, List<CanonicalLine> lines) {
        return LineIdentity.sha256(lines.stream().map(line -> canonicalLine(statementRef, line)).sorted()
                .collect(Collectors.joining("\n")));
    }

    private static String canonicalLine(String statementRef, CanonicalLine line) {
        return switch (line) {
            case RemittanceLine r -> join(statementRef, r.awb(), r.orderNumber(), r.txnDate(), r.status(), r.codMinor(),
                    r.fees().entrySet().stream().map(e -> e.getKey().name() + "=" + e.getValue()).sorted()
                            .collect(Collectors.joining(",")), r.vatMinor(), r.netMinor());
            case BankLine b -> join(statementRef, b.txnDate(), b.valueDate(), b.description(), b.reference(),
                    b.amountMinor(), b.balanceAfterMinor());
            default -> join(statementRef, LineIdentity.lineHash(LineIdentity.payload(line)));
        };
    }

    private static String join(Object... parts) {
        StringBuilder text = new StringBuilder();
        for (Object part : parts) {
            text.append(text.isEmpty() ? "" : "|").append(part == null ? "" : part);
        }
        return text.toString();
    }

    /** The columns {@code dsl} binds in {@code book}, with the cells that hold their header texts. */
    public static List<TemplateBindingView> bindings(RawBook book, TemplateDsl dsl) {
        if (dsl.header() == null || book.format() != dsl.format()) {
            return List.of();
        }
        RawSheet sheet = dsl.sheet() == null ? book.sheetAt(1)
                : dsl.sheet().name() != null ? book.sheet(dsl.sheet().name()) : book.sheetAt(dsl.sheet().position());
        if (sheet == null) {
            return List.of();
        }
        List<TemplateBindingView> views = new ArrayList<>();
        for (TemplateDsl.ColumnBinding binding : dsl.columns()) {
            int column = binding.column() != null ? Columns.index(binding.column())
                    : column(sheet, dsl.header(), binding.header());
            if (column < 0) {
                continue;
            }
            List<String> path = new ArrayList<>();
            List<String> cells = new ArrayList<>();
            for (int row = dsl.header().firstRow(); row <= dsl.header().lastRow(); row++) {
                String text = sheet.headerText(row, column);
                if (text == null || text.isBlank()) {
                    continue;
                }
                CellRange merged = sheet.text(row, column) == null ? sheet.mergedAt(row, column) : null;
                String cell = merged == null ? Columns.letter(column) + row
                        : Columns.letter(merged.firstColumn()) + merged.firstRow();
                String canonical = ArabicText.canonicalize(text).strip();
                if (path.isEmpty() || !path.getLast().equals(canonical)) {
                    path.add(canonical);
                    cells.add(cell);
                }
            }
            String sample = sheet.text(dsl.data().firstRow(), column);
            views.add(new TemplateBindingView(binding.field(), path, cells,
                    sample == null ? null : Columns.letter(column) + dsl.data().firstRow(), sample));
        }
        return views;
    }

    /** The first column whose header path equals {@code path} (compared like the parser), or -1. */
    private static int column(RawSheet sheet, TemplateDsl.HeaderRows header, List<String> path) {
        List<String> wanted = path.stream().map(ArabicText::normalizeForMatch).toList();
        for (int c = 0; c < sheet.columnCount(); c++) {
            if (LayoutFingerprint.headerPath(sheet, header.firstRow(), header.rowCount(), c).stream()
                    .map(ArabicText::normalizeForMatch).toList().equals(wanted)) {
                return c;
            }
        }
        return -1;
    }
}
