package app.mizan.intake.internal.read;

import app.mizan.intake.internal.RejectReason;
import app.mizan.intake.internal.template.FileFormat;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.openxml4j.exceptions.OpenXML4JException;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.util.XMLHelper;
import org.apache.poi.xssf.eventusermodel.ReadOnlySharedStringsTable;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.model.StylesTable;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Reads an XLSX workbook with POI's event API (docs/spec/intake.md 8.5, D22): the workbook part (sheet names, order,
 * visibility, the 1900/1904 date system), the styles (date formats) and the read-only shared strings first, then each
 * sheet's XML with a SAX handler that keeps every non-blank cell and the merged regions (which come after
 * {@code sheetData}). Numbers keep their exact decimal text; date-styled numbers become {@link LocalDate} in the
 * workbook's date system; formulas are never evaluated (the cached value is read; none = blank); external links are
 * never followed. Parsers are POI's secure factories ({@code XMLHelper}): no DTDs, no external entities.
 */
public final class XlsxFiles {

    static {
        ZipSecureFile.setMinInflateRatio(ZipGuard.MIN_INFLATE_RATIO);
        ZipSecureFile.setMaxEntrySize(ZipGuard.MAX_ENTRY_BYTES);
        ZipSecureFile.setMaxFileCount(ZipGuard.MAX_ENTRIES);
    }

    private static final String RELATIONSHIPS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";

    private XlsxFiles() {
    }

    /** Reads every sheet; call {@link ZipGuard#inspect} first. */
    public static RawBook read(byte[] bytes) {
        try (OPCPackage pkg = OPCPackage.open(new ByteArrayInputStream(bytes))) {
            XSSFReader reader = new XSSFReader(pkg);
            WorkbookHandler workbook = new WorkbookHandler();
            try (InputStream in = reader.getWorkbookData()) {
                parse(in, workbook);
            }
            StylesTable styles = reader.getStylesTable();
            ReadOnlySharedStringsTable strings = new ReadOnlySharedStringsTable(pkg, false);
            List<RawSheet> sheets = new ArrayList<>();
            int position = 0;
            for (SheetEntry entry : workbook.sheets) {
                position++;
                RawSheet sheet = new RawSheet(entry.name, position, entry.hidden);
                try (InputStream in = reader.getSheet(entry.relationshipId)) {
                    parse(in, new SheetHandler(sheet, styles, strings, workbook.date1904));
                }
                sheets.add(sheet);
            }
            return new RawBook(FileFormat.XLSX, sheets, workbook.date1904, null);
        } catch (ReadFailure e) {
            throw e;
        } catch (SaxStop e) {
            throw (ReadFailure) e.getCause();
        } catch (SAXException e) {
            if (e.getException() instanceof SaxStop stop) {
                throw (ReadFailure) stop.getCause();
            }
            if (e.getCause() instanceof ReadFailure failure) {
                throw failure;
            }
            throw new ReadFailure(RejectReason.UNSAFE_CONTENT, "A workbook part is not safe XML: " + e.getMessage(), e);
        } catch (IOException | OpenXML4JException | RuntimeException e) {
            String message = String.valueOf(e.getMessage());
            RejectReason reason = message.contains("Zip bomb") || message.contains("inflate")
                    || message.contains("exceed") ? RejectReason.UNSAFE_CONTENT : RejectReason.UNSUPPORTED_FORMAT;
            throw new ReadFailure(reason, "The workbook cannot be read: " + message, e);
        }
    }

    private static void parse(InputStream in, DefaultHandler handler) throws IOException, SAXException {
        try {
            XMLReader xml = XMLHelper.newXMLReader();
            xml.setContentHandler(handler);
            xml.parse(new InputSource(in));
        } catch (javax.xml.parsers.ParserConfigurationException e) {
            throw new IllegalStateException("No secure XML parser", e);
        }
    }

    private record SheetEntry(String name, String relationshipId, boolean hidden) {
    }

    private static final class WorkbookHandler extends DefaultHandler {

        final List<SheetEntry> sheets = new ArrayList<>();
        boolean date1904;

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes) {
            String name = local(localName, qName);
            if (name.equals("workbookPr")) {
                String value = attributes.getValue("date1904");
                date1904 = "1".equals(value) || "true".equalsIgnoreCase(value);
            } else if (name.equals("sheet")) {
                String rid = attributes.getValue(RELATIONSHIPS, "id");
                if (rid == null) {
                    rid = attributes.getValue("r:id");
                }
                String state = attributes.getValue("state");
                sheets.add(new SheetEntry(attributes.getValue("name"), rid,
                        state != null && !state.equals("visible")));
            }
        }
    }

    private static final class SheetHandler extends DefaultHandler {

        private final RawSheet sheet;
        private final StylesTable styles;
        private final ReadOnlySharedStringsTable strings;
        private final boolean date1904;
        private final Map<Integer, Boolean> dateStyles = new HashMap<>();
        private final StringBuilder text = new StringBuilder();
        private List<RawCell> rowCells = new ArrayList<>();
        private int row;
        private int rowCount;
        private int column;
        private String type;
        private int style;
        private boolean inValue;
        private boolean inInlineText;
        private boolean hasValue;

        SheetHandler(RawSheet sheet, StylesTable styles, ReadOnlySharedStringsTable strings, boolean date1904) {
            this.sheet = sheet;
            this.styles = styles;
            this.strings = strings;
            this.date1904 = date1904;
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes) {
            switch (local(localName, qName)) {
                case "row" -> {
                    String r = attributes.getValue("r");
                    row = r == null ? row + 1 : Integer.parseInt(r);
                    rowCount++;
                    if (row > TextFiles.MAX_ROWS || rowCount > TextFiles.MAX_ROWS) {
                        throw new SaxStop(ReadFailure.unsafe("Sheet " + sheet.name() + " has more than "
                                + TextFiles.MAX_ROWS + " rows"));
                    }
                    rowCells = new ArrayList<>();
                    column = -1;
                }
                case "c" -> {
                    String ref = attributes.getValue("r");
                    column = ref == null ? column + 1 : Columns.CellRef.parse(ref).column();
                    if (column >= TextFiles.MAX_COLUMNS) {
                        throw new SaxStop(ReadFailure.unsafe("Sheet " + sheet.name() + " has more than "
                                + TextFiles.MAX_COLUMNS + " columns"));
                    }
                    type = attributes.getValue("t");
                    String s = attributes.getValue("s");
                    style = s == null ? 0 : Integer.parseInt(s);
                    text.setLength(0);
                    hasValue = false;
                }
                case "v" -> {
                    inValue = true;
                    hasValue = true;
                    text.setLength(0);
                }
                case "t" -> {
                    if ("inlineStr".equals(type)) {
                        inInlineText = true;
                        hasValue = true;
                    }
                }
                case "mergeCell" -> {
                    String ref = attributes.getValue("ref");
                    if (ref != null) {
                        sheet.addMerged(CellRange.parse(ref));
                    }
                }
                default -> {
                }
            }
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            if (inValue || inInlineText) {
                text.append(ch, start, length);
                if (text.length() > TextFiles.MAX_CELL_CHARS) {
                    throw new SaxStop(ReadFailure.unsafe("A cell of sheet " + sheet.name() + " is longer than 32 KB"));
                }
            }
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            switch (local(localName, qName)) {
                case "v" -> inValue = false;
                case "t" -> inInlineText = false;
                case "c" -> {
                    if (hasValue) {
                        RawCell cell = cell(text.toString());
                        if (cell != null) {
                            rowCells.add(cell);
                        }
                    }
                }
                case "row" -> sheet.putRow(row, rowCells);
                default -> {
                }
            }
        }

        private RawCell cell(String value) {
            String t = type == null ? "n" : type;
            switch (t) {
                case "s" -> {
                    String shared = strings.getItemAt(Integer.parseInt(value.strip())).getString();
                    return shared == null || shared.isEmpty() ? null : RawCell.text(column, shared);
                }
                case "str", "inlineStr" -> {
                    return value.isEmpty() ? null : RawCell.text(column, value);
                }
                case "b" -> {
                    return new RawCell(column, RawCell.Kind.BOOLEAN, "1".equals(value.strip()) ? "TRUE" : "FALSE",
                            null, null);
                }
                case "e" -> {
                    return new RawCell(column, RawCell.Kind.ERROR, value, null, null);
                }
                case "d" -> {
                    String iso = value.strip();
                    return RawCell.date(column, LocalDate.parse(iso.length() > 10 ? iso.substring(0, 10) : iso), null);
                }
                default -> {
                    if (value.isBlank()) {
                        return null;
                    }
                    BigDecimal number = new BigDecimal(value.strip());
                    if (isDateStyle(style)) {
                        return RawCell.date(column, serialToDate(number, date1904), number);
                    }
                    return RawCell.number(column, number);
                }
            }
        }

        private boolean isDateStyle(int index) {
            return dateStyles.computeIfAbsent(index, i -> {
                if (styles == null || i < 0 || i >= styles.getNumCellStyles()) {
                    return false;
                }
                XSSFCellStyle cellStyle = styles.getStyleAt(i);
                return cellStyle != null && DateUtil.isADateFormat(cellStyle.getDataFormat(),
                        cellStyle.getDataFormatString());
            });
        }
    }

    /** The date of an Excel serial number (whole days) in the 1900 or 1904 system. */
    public static LocalDate serialToDate(BigDecimal serial, boolean date1904) {
        long days = serial.setScale(0, java.math.RoundingMode.FLOOR).longValueExact();
        if (date1904) {
            return LocalDate.of(1904, 1, 1).plusDays(days);
        }
        // 1900 system: serial 1 = 1900-01-01, and Excel counts a non-existent 29 Feb 1900 (serial 60)
        if (days < 60) {
            return LocalDate.of(1899, 12, 31).plusDays(days);
        }
        return LocalDate.of(1899, 12, 30).plusDays(days);
    }

    private static String local(String localName, String qName) {
        if (localName != null && !localName.isEmpty()) {
            return localName;
        }
        int colon = qName.indexOf(':');
        return colon < 0 ? qName : qName.substring(colon + 1);
    }

    /** Carries a {@link ReadFailure} out of a SAX callback. */
    private static final class SaxStop extends RuntimeException {

        SaxStop(ReadFailure failure) {
            super(failure.getMessage(), failure);
        }
    }
}
