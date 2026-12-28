package app.mizan.intake.ai;

import app.mizan.ai.MaskTokens;
import app.mizan.ai.PiiDetector;
import app.mizan.ai.PiiFinding;
import app.mizan.intake.internal.parse.DateReader;
import app.mizan.intake.internal.parse.LayoutFingerprint;
import app.mizan.intake.internal.parse.NumberReader;
import app.mizan.intake.internal.read.CellRange;
import app.mizan.intake.internal.read.Columns;
import app.mizan.intake.internal.read.RawBook;
import app.mizan.intake.internal.read.RawCell;
import app.mizan.intake.internal.read.RawSheet;
import app.mizan.platform.text.ArabicText;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * The masked, sampled copy of a file that the model may see (r3.md 4.2): cells are classified by content, never by
 * column name. Amounts, dates, identifiers, headers and low-cardinality texts stay verbatim; everything else and every
 * {@link PiiDetector} finding becomes a token. Hidden sheets are left out.
 */
final class MaskedFile {

    static final int FIRST_ROWS = 10;
    static final int SHAPE_ROWS = 10;
    static final int LAST_ROWS = 15;
    static final int WHOLE_SHEET_ROWS = 40;
    static final int KEY_VALUE_CELLS = 2;
    static final int MAX_LABEL = 60;
    static final int MAX_LEADING_ROWS = 30;

    private static final Pattern IDENTIFIER = Pattern.compile("#?[A-Za-z]{0,4}[-/]?[0-9٠-٩۰-۹]{4,14}");
    private static final Pattern MONTH_NAME_DATE = Pattern.compile("[0-9]{1,2}[- /][A-Za-z]{3}[- /][0-9]{2,4}");
    private static final Pattern CURRENCY = Pattern.compile("(?i)EGP|SAR|USD|EUR|AED|L\\.?E\\.?|ج\\.?م\\.?|جنيه|ر\\.?س\\.?|ريال");
    /** A label of a totals row; kept in the footer region although it sits in a high-cardinality column. */
    private static final Pattern FOOTER_LABEL = Pattern.compile(
            ".*(\\btotals?\\b|\\bsum\\b|balance|\\bcount\\b|اجمالي|مجموع|رصيد|عدد).*");
    private static final Set<String> FILE_WORDS = Set.of("statement", "report", "remittance", "settlement", "cod",
            "bank", "account", "export", "final", "copy", "كشف", "حساب", "تقرير", "xlsx", "csv", "txt");

    /** A masked cell: its text and its stored type (TEXT, NUMBER, DATE, BOOLEAN or ERROR). */
    record Cell(String text, RawCell.Kind kind) {
    }

    /** A sampled sheet: masked cells by row (1-based) and column (zero-based). */
    record Sheet(RawSheet raw, int firstDataRow, NavigableMap<Integer, NavigableMap<Integer, Cell>> rows) {

        /** The masked cell, or null when blank or not sampled. */
        Cell cell(int row, int column) {
            NavigableMap<Integer, Cell> cells = rows.get(row);
            return cells == null ? null : cells.get(column);
        }
    }

    private final PiiDetector detector = new PiiDetector();
    private final MaskTokens tokens = new MaskTokens();
    private final Map<String, Map<String, Object>> legend = new LinkedHashMap<>();
    private final Map<String, Integer> masked = new TreeMap<>();
    private final Map<String, Sheet> sheets = new LinkedHashMap<>();
    private final String fileName;
    private final RawBook book;
    private int kept;
    private int sampledRows;

    private MaskedFile(RawBook book, String fileName) {
        this.book = book;
        this.fileName = maskFileName(fileName);
    }

    static MaskedFile of(RawBook book, String fileName) {
        MaskedFile file = new MaskedFile(book, fileName);
        RawSheet data = LayoutFingerprint.dataSheet(book);
        for (RawSheet sheet : book.sheets()) {
            if (!sheet.hidden()) {
                file.add(sheet, sheet != data && sheet.nonBlankRowCount() <= WHOLE_SHEET_ROWS);
            }
        }
        return file;
    }

    /** The visible sheet with this name (compared canonically), or null. */
    Sheet sheet(String name) {
        return sheets.get(canonical(name));
    }

    RawBook book() {
        return book;
    }

    static String canonical(String text) {
        return text == null ? "" : ArabicText.canonicalize(text).strip();
    }

    // --- sampling ----------------------------------------------------------------------------------------------------

    private void add(RawSheet sheet, boolean whole) {
        List<Integer> filled = new ArrayList<>();
        int firstData = 0;
        for (int row = 1; row <= sheet.lastRow(); row++) {
            if (sheet.isBlank(row)) {
                continue;
            }
            filled.add(row);
            if (firstData == 0 && dataLike(sheet, row)) {
                firstData = row;
            }
        }
        Set<Integer> sample = new TreeSet<>();
        if (whole) {
            sample.addAll(filled);
        } else {
            int seenData = 0;
            int leading = 0;
            int extra = 0;
            Set<String> shapes = new HashSet<>();
            for (int row : filled) {
                if (firstData == 0 || row < firstData) {
                    if (leading++ < MAX_LEADING_ROWS) {
                        sample.add(row);
                    }
                } else if (seenData < FIRST_ROWS) {
                    sample.add(row);
                    shapes.addAll(shapes(sheet, row));
                    seenData += dataLike(sheet, row) ? 1 : 0;
                } else if (extra < SHAPE_ROWS && shapes.addAll(shapes(sheet, row))) {
                    sample.add(row);
                    extra++;
                }
            }
            // what is left of the shape budget goes to negative amounts: they decide the sign convention
            for (int row : filled) {
                if (extra < SHAPE_ROWS && firstData > 0 && row > firstData && !sample.contains(row)
                        && negative(sheet, row)) {
                    sample.add(row);
                    extra++;
                }
            }
            sample.addAll(filled.subList(Math.max(0, filled.size() - LAST_ROWS), filled.size()));
        }
        Set<Integer> repetitive = repetitiveColumns(sheet, firstData);
        // without data rows: a short key/value sheet is all labels, in any other sheet only the first row is
        boolean keyValue = whole && filled.stream().allMatch(row -> sheet.cells(row).size() <= KEY_VALUE_CELLS);
        int labelsBefore = firstData > 0 ? firstData : keyValue ? Integer.MAX_VALUE
                : filled.isEmpty() ? 0 : filled.getFirst() + 1;
        int footerFrom = filled.isEmpty() ? 0 : filled.get(Math.max(0, filled.size() - LAST_ROWS));
        NavigableMap<Integer, NavigableMap<Integer, Cell>> rows = new TreeMap<>();
        for (int row : sample) {
            NavigableMap<Integer, Cell> cells = new TreeMap<>();
            for (RawCell cell : sheet.cells(row)) {
                cells.put(cell.column(), mask(cell, row < labelsBefore, repetitive.contains(cell.column()),
                        row >= footerFrom));
            }
            rows.put(row, cells);
        }
        sampledRows += rows.size();
        sheets.put(canonical(sheet.name()), new Sheet(sheet, firstData, rows));
    }

    /** At least 3 non-blank cells, one of them a number or a date. */
    static boolean dataLike(RawSheet sheet, int row) {
        List<RawCell> cells = sheet.cells(row);
        return cells.size() >= 3 && cells.stream().anyMatch(MaskedFile::numberOrDate);
    }

    private static boolean numberOrDate(RawCell cell) {
        return cell.kind() == RawCell.Kind.NUMBER || cell.kind() == RawCell.Kind.DATE
                || (cell.isText() && (amount(cell.text()) || date(cell.text())));
    }

    private static boolean amount(String text) {
        return NumberReader.looksNumeric(CURRENCY.matcher(text).replaceAll("").strip());
    }

    private static boolean date(String text) {
        return DateReader.looksLikeDate(text) || MONTH_NAME_DATE.matcher(canonical(text)).matches();
    }

    private static boolean negative(RawSheet sheet, int row) {
        return sheet.cells(row).stream().map(cell -> cell.text().strip())
                .anyMatch(text -> text.matches("\\([^()]*\\p{Nd}\\)|[-\u2212]\\p{Nd}.*|.*\\p{Nd}[-\u2212]"));
    }

    /** One entry per cell: column, digit set, sign form, separators; plain texts all look alike. */
    private static Set<String> shapes(RawSheet sheet, int row) {
        Set<String> shapes = new HashSet<>();
        for (int column = 0; column < sheet.columnCount(); column++) {
            RawCell cell = sheet.cell(row, column);
            String shape;
            if (cell == null) {
                shape = "blank";
            } else if (!cell.isText() || !numberOrDate(cell)) {
                shape = cell.kind().name();
            } else {
                StringBuilder form = new StringBuilder();
                for (char c : cell.text().toCharArray()) {
                    char mark = c >= '0' && c <= '9' ? '9' : c >= '٠' && c <= '٩' ? 'a' : c >= '۰' && c <= '۹' ? 'e' : c;
                    if (form.indexOf(String.valueOf(mark)) < 0) {
                        form.append(mark);
                    }
                }
                shape = form.toString();
            }
            shapes.add(column + ":" + shape);
        }
        return shapes;
    }

    /** Columns whose texts repeat over the whole file: at most 12 distinct, each 5 times on average. */
    private static Set<Integer> repetitiveColumns(RawSheet sheet, int firstData) {
        Set<Integer> columns = new HashSet<>();
        for (int column = 0; firstData > 0 && column < sheet.columnCount(); column++) {
            Set<String> distinct = new HashSet<>();
            int filled = 0;
            for (int row = firstData; row <= sheet.lastRow(); row++) {
                String text = sheet.text(row, column);
                if (text != null) {
                    filled++;
                    distinct.add(canonical(text));
                }
            }
            if (distinct.size() <= 12 && distinct.size() * 5 <= filled) {
                columns.add(column);
            }
        }
        return columns;
    }

    // --- masking -----------------------------------------------------------------------------------------------------

    private Cell mask(RawCell cell, boolean label, boolean repetitive, boolean footer) {
        String text = cell.text();
        List<PiiFinding> findings = detector.scan(text);
        boolean keep = !cell.isText() || amount(text) || date(text) || IDENTIFIER.matcher(text.strip()).matches()
                || (label && text.length() <= MAX_LABEL) || repetitive
                || (footer && text.length() <= MAX_LABEL
                        && FOOTER_LABEL.matcher(ArabicText.normalizeForMatch(text)).matches());
        if (!keep) {
            masked.merge("TEXT", 1, Integer::sum);
            return new Cell(textToken(text), cell.kind());
        }
        if (findings.isEmpty()) {
            kept++;
            return new Cell(text, cell.kind());
        }
        findings.forEach(finding -> masked.merge(finding.kind().name(), 1, Integer::sum));
        return new Cell(tokens.mask(text, detector), cell.kind());
    }

    private String textToken(String text) {
        String token = tokens.token("TEXT", text);
        legend.computeIfAbsent(token, ignored -> {
            boolean arabic = text.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.ARABIC
                    && Character.isLetter(c));
            boolean latin = text.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.LATIN);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("script", arabic && latin ? "mixed" : arabic ? "arabic" : "latin");
            entry.put("length", text.length());
            return entry;
        });
        return token;
    }

    private String maskFileName(String name) {
        StringBuilder out = new StringBuilder();
        for (String part : tokens.mask(name, detector).split("(?<=[-_ .])|(?=[-_ .])")) {
            boolean plain = part.isEmpty() || part.codePoints().noneMatch(Character::isLetter) || part.contains("«")
                    || FILE_WORDS.contains(part.toLowerCase(java.util.Locale.ROOT)) || IDENTIFIER.matcher(part).matches();
            out.append(plain ? part : textToken(part));
        }
        return out.toString();
    }

    // --- views -------------------------------------------------------------------------------------------------------

    /** The input of the prompt, in a stable order. Texts are plain strings; other cells are {@code {v, t}}. */
    Map<String, Object> asInput(String kindHint) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Sheet sheet : sheets.values()) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("name", sheet.raw().name());
            view.put("position", sheet.raw().position());
            view.put("lastRow", sheet.raw().lastRow());
            view.put("columns", sheet.raw().columnCount());
            view.put("merged", sheet.raw().merged().stream().map(CellRange::toString).toList());
            List<Map<String, Object>> rows = new ArrayList<>();
            sheet.rows().forEach((row, cells) -> {
                Map<String, Object> line = new LinkedHashMap<>();
                line.put("row", row);
                cells.forEach((column, cell) -> line.put(Columns.letter(column), cell.kind() == RawCell.Kind.TEXT
                        ? cell.text() : typed(cell)));
                rows.add(line);
            });
            view.put("rows", rows);
            list.add(view);
        }
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("fileName", fileName);
        input.put("format", book.format().name());
        input.put("kindHint", kindHint);
        input.put("sheets", list);
        input.put("legend", legend);
        return input;
    }

    private static Map<String, Object> typed(Cell cell) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("v", cell.text());
        map.put("t", cell.kind().name());
        return map;
    }

    /** The payload of INPUT_RECEIVED: counts only. */
    Map<String, Object> summary() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("sheets", sheets.size());
        map.put("rowsSampled", sampledRows);
        map.put("cellsKept", kept);
        map.put("cellsMasked", new TreeMap<>(masked));
        return map;
    }
}
