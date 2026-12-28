package app.mizan.seed.generator;

import app.mizan.seed.generator.GeneratedWorld.Fee;
import app.mizan.seed.generator.GeneratedWorld.ProviderStatement;
import app.mizan.seed.generator.GeneratedWorld.StatementLine;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.stream.Collectors;

/**
 * The equivalence hash of a parsed statement (docs/spec/r3.md 4.5). One canonical line per parcel:
 *
 * <pre>statementRef|awb|orderRef|eventDate|status|codMinor|fees|vatMinor|netMinor</pre>
 *
 * with ASCII digits, the order reference as printed, the ISO date, the {@code RemittanceStatus} name, and
 * {@code fees = TYPE=minor} joined with {@code ,} in alphabetical type order without zero fees. The hash is the SHA-256
 * (hex) of the lines sorted lexicographically and joined with {@code \n}.
 */
public final class CanonicalLines {

    private CanonicalLines() {
    }

    /** @param digitsOnly the layout prints the order number without its letters ({@code 8196} for {@code SB8196}) */
    public static String line(String statementRef, StatementLine l, boolean digitsOnly) {
        String fees = l.fees().stream().filter(f -> f.netMinor() != 0)
                .collect(Collectors.toMap(Fee::type, Fee::netMinor, Long::sum, java.util.TreeMap::new))
                .entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(","));
        String order = l.orderRef() == null ? "" : digitsOnly ? l.orderRef().replaceAll("\\D", "") : l.orderRef();
        return String.join("|", statementRef, l.awb(), order, l.eventDate().toString(), status(l),
                Long.toString(l.codMinor()), fees, Long.toString(l.vatMinor()), Long.toString(l.netMinor()));
    }

    public static String sha256(ProviderStatement s, boolean digitsOnly) {
        return sha256(s.lines().stream().map(l -> line(s.statementRef(), l, digitsOnly)).toList());
    }

    public static String sha256(Collection<String> lines) {
        return WorldFiles.sha256(lines.stream().sorted().collect(Collectors.joining("\n"))
                .getBytes(StandardCharsets.UTF_8));
    }

    /** The {@code RemittanceStatus} name of a generated line. */
    static String status(StatementLine l) {
        return l.kind().equals("FORWARD") ? l.status() : l.kind();
    }
}
