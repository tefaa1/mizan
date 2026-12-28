package app.mizan.intake.internal.read;

import app.mizan.intake.internal.template.FileFormat;
import app.mizan.platform.text.ArabicText;
import java.util.List;
import java.util.Objects;

/**
 * A file read into memory: its sheets (one for CSV and MT940) and, for MT940, the parsed statement.
 *
 * @param date1904 XLSX only: the workbook uses the 1904 date system
 * @param mt940    MT940 only: the tags read by the built-in parser
 */
public record RawBook(FileFormat format, List<RawSheet> sheets, boolean date1904, Mt940.Statement mt940) {

    public RawBook {
        Objects.requireNonNull(format, "format");
        sheets = List.copyOf(sheets);
    }

    /** The sheet with this name (compared after canonicalization), or null. */
    public RawSheet sheet(String name) {
        if (name == null) {
            return null;
        }
        String wanted = ArabicText.canonicalize(name).strip();
        for (RawSheet sheet : sheets) {
            if (ArabicText.canonicalize(sheet.name()).strip().equals(wanted)) {
                return sheet;
            }
        }
        return null;
    }

    /** The sheet at a 1-based position, or null. */
    public RawSheet sheetAt(int position) {
        return position >= 1 && position <= sheets.size() ? sheets.get(position - 1) : null;
    }

    /** The first visible sheet (the first sheet when all are hidden), or null for a file without sheets. */
    public RawSheet firstVisible() {
        for (RawSheet sheet : sheets) {
            if (!sheet.hidden()) {
                return sheet;
            }
        }
        return sheets.isEmpty() ? null : sheets.get(0);
    }
}
