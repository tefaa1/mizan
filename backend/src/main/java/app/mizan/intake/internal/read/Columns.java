package app.mizan.intake.internal.read;

/** Column letters as a spreadsheet shows them: {@code A} is index 0, {@code Z} 25, {@code AA} 26. */
public final class Columns {

    private Columns() {
    }

    /** The zero-based index of a column letter ({@code "A"} -> 0). */
    public static int index(String letters) {
        if (letters == null || letters.isEmpty()) {
            throw new IllegalArgumentException("No column letter");
        }
        int index = 0;
        for (int i = 0; i < letters.length(); i++) {
            char c = letters.charAt(i);
            if (c < 'A' || c > 'Z') {
                throw new IllegalArgumentException("Not a column letter: " + letters);
            }
            index = index * 26 + (c - 'A' + 1);
        }
        return index - 1;
    }

    /** The letter of a zero-based column index (0 -> {@code "A"}). */
    public static String letter(int index) {
        if (index < 0) {
            throw new IllegalArgumentException("Negative column index " + index);
        }
        StringBuilder letters = new StringBuilder();
        int n = index + 1;
        while (n > 0) {
            int rem = (n - 1) % 26;
            letters.insert(0, (char) ('A' + rem));
            n = (n - 1) / 26;
        }
        return letters.toString();
    }

    /** A cell reference such as {@code B4}: its 1-based row and zero-based column. */
    public record CellRef(int row, int column) {

        public static CellRef parse(String reference) {
            int split = 0;
            while (split < reference.length() && Character.isLetter(reference.charAt(split))) {
                split++;
            }
            if (split == 0 || split == reference.length()) {
                throw new IllegalArgumentException("Not a cell reference: " + reference);
            }
            return new CellRef(Integer.parseInt(reference.substring(split)), index(reference.substring(0, split)));
        }

        @Override
        public String toString() {
            return letter(column) + row;
        }
    }
}
