package app.mizan.seed.generator;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.seed.generator.GeneratedWorld.ProviderStatement;
import app.mizan.seed.generator.GeneratorFixtures.Rendered;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.commons.csv.CSVRecord;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Bank files, the subset-sum plan (brute force) and the go-live tie-out, all read back from the rendered files. */
class BankAndGoLiveTest {

    record PcbLine(LocalDate date, LocalDate valueDate, String narration, long amountMinor, long balanceMinor) {
    }

    record Pcb(long openingMinor, List<PcbLine> lines, long debitsMinor, long creditsMinor, long closingMinor) {
    }

    static Pcb pcb(byte[] bytes) {
        try (XSSFWorkbook wb = GeneratorFixtures.xlsx(bytes)) {
            Sheet sh = wb.getSheet(StatementWriters.PCB_SHEET);
            Row header = sh.getRow(StatementWriters.PCB_HEADER_ROW - 1);
            for (int i = 0; i < StatementWriters.PCB_HEADER.size(); i++) {
                assertThat(GeneratorFixtures.text(header, i)).isEqualTo(StatementWriters.PCB_HEADER.get(i));
            }
            Row opening = sh.getRow(StatementWriters.PCB_HEADER_ROW);
            assertThat(GeneratorFixtures.text(opening, 2)).isEqualTo("رصيد افتتاحي");
            long open = GeneratorFixtures.minor(GeneratorFixtures.number(opening, 5));
            List<PcbLine> lines = new ArrayList<>();
            int r = StatementWriters.PCB_HEADER_ROW + 1;
            for (; !GeneratorFixtures.text(sh.getRow(r), 2).equals("إجمالي الحركات"); r++) {
                Row row = sh.getRow(r);
                long debit = row.getCell(3) == null ? 0 : GeneratorFixtures.minor(GeneratorFixtures.number(row, 3));
                long credit = row.getCell(4) == null ? 0 : GeneratorFixtures.minor(GeneratorFixtures.number(row, 4));
                lines.add(new PcbLine(DateUtil.getLocalDateTime(GeneratorFixtures.number(row, 0)).toLocalDate(),
                        DateUtil.getLocalDateTime(GeneratorFixtures.number(row, 1)).toLocalDate(),
                        GeneratorFixtures.text(row, 2), credit - debit,
                        GeneratorFixtures.minor(GeneratorFixtures.number(row, 5))));
            }
            Row totals = sh.getRow(r);
            Row closing = sh.getRow(r + 1);
            assertThat(GeneratorFixtures.text(closing, 2)).isEqualTo("رصيد ختامي");
            return new Pcb(open, lines, GeneratorFixtures.minor(GeneratorFixtures.number(totals, 3)),
                    GeneratorFixtures.minor(GeneratorFixtures.number(totals, 4)),
                    GeneratorFixtures.minor(GeneratorFixtures.number(closing, 5)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static int subsets(long[] values, long target, long tolerance) {
        return WorldGenerator.countSubsets(values, target, tolerance);
    }

    @ParameterizedTest(name = "heldOut={0}")
    @ValueSource(booleans = {false, true})
    void pcbStatementIsContinuousAndPlansTheMatchingCases(boolean heldOut) {
        Rendered r = GeneratorFixtures.get(heldOut);
        Pcb pcb = pcb(r.files().get("pcb-statement-2026-11.xlsx"));
        long balance = pcb.openingMinor();
        long debits = 0;
        long credits = 0;
        for (PcbLine l : pcb.lines()) {
            balance += l.amountMinor();
            assertThat(l.balanceMinor()).isEqualTo(balance);
            if (l.amountMinor() < 0) {
                debits -= l.amountMinor();
            } else {
                credits += l.amountMinor();
            }
        }
        assertThat(pcb.debitsMinor()).isEqualTo(debits);
        assertThat(pcb.creditsMinor()).isEqualTo(credits);
        assertThat(pcb.closingMinor()).isEqualTo(balance);

        // Nile remittance nets, read from the eight rendered Nile statements
        List<ProviderStatement> nile = r.world().statements().stream().filter(s -> s.providerCode().equals("NILE"))
                .toList();
        long[] nets = new long[nile.size()];
        for (int i = 0; i < nets.length; i++) {
            nets[i] = GeneratorFixtures.parse(nile.get(i).layout(), r.files().get(nile.get(i).fileName())).footer()
                    .netMinor();
        }
        Map<String, Long> credit = new HashMap<>();
        for (PcbLine l : pcb.lines()) {
            if (l.narration().contains("نايل") || l.narration().contains("نيل")) {
                credit.put(l.date() + (l.narration().startsWith("حواله") ? "-typo" : ""), l.amountMinor());
            }
        }
        long unique = credit.get("2026-11-16");
        long ambiguous = credit.get("2026-11-24");
        long oneToOne = credit.get("2026-11-29");
        long leftover = credit.get("2026-11-30-typo");
        assertThat(unique).isEqualTo(nets[1] + nets[2] + nets[3]);
        assertThat(subsets(nets, unique, 0)).isEqualTo(1);
        assertThat(subsets(nets, unique, WorldGenerator.BANK_TOLERANCE_MINOR)).isEqualTo(1);
        assertThat(nets[4]).isEqualTo(nets[5]).isEqualTo(ambiguous);
        assertThat(subsets(nets, ambiguous, 0)).isEqualTo(2);
        assertThat(subsets(nets, ambiguous, WorldGenerator.BANK_TOLERANCE_MINOR)).isEqualTo(2);
        assertThat(subsets(nets, oneToOne, 0)).isEqualTo(1);
        assertThat(oneToOne).isEqualTo(nets[6]);
        assertThat(leftover).isEqualTo(nets[0]);
        assertThat(subsets(nets, leftover, 0)).isEqualTo(1);
        EgCalendar cal = EgCalendar.INSTANCE;
        assertThat(cal.businessDaysBetween(nile.get(0).statementDate(), LocalDate.of(2026, 11, 30)))
                .as("the leftover arrives far outside Nile's lag + grace").isGreaterThan(10);

        // Swift remittances carry their statement ref
        ProviderStatement sep = r.world().statement("SWIFT", "SWF-2026-09", 1);
        ProviderStatement oct = r.world().statement("SWIFT", "SWF-2026-10", 2);
        assertThat(pcb.lines()).anySatisfy(l -> {
            assertThat(l.narration()).contains("SWF-2026-09");
            assertThat(l.amountMinor()).isEqualTo(sep.netMinor());
            assertThat(l.date()).isEqualTo(LocalDate.of(2026, 11, 2));
        });
        assertThat(pcb.lines()).anySatisfy(l -> {
            assertThat(l.narration()).contains("SWF-2026-10");
            assertThat(l.amountMinor()).isEqualTo(oct.netMinor());
        });
        assertThat(pcb.lines()).anySatisfy(l -> assertThat(l.narration()).contains("XFER-20261112"));
    }

    private static final Pattern LINE61 =
            Pattern.compile(":61:(\\d{6})(\\d{4})(C|D)(\\d+,\\d{2})(N[A-Z]{3})([^/]+)//(\\S+)");

    @ParameterizedTest(name = "heldOut={0}")
    @ValueSource(booleans = {false, true})
    void mt940IsValidAndBalancesAndCarriesShipHubRefs(boolean heldOut) {
        Rendered r = GeneratorFixtures.get(heldOut);
        String text = new String(r.files().get("dtb-statement-2026-11.mt940"), StandardCharsets.US_ASCII);
        assertThat(text).doesNotContain("\n\n").endsWith("-\r\n");
        List<String> lines = List.of(text.split("\r\n"));
        assertThat(lines.get(0)).startsWith(":20:");
        assertThat(lines.get(1)).isEqualTo(":25:DTBEEGCA/1002003004");
        assertThat(lines.get(2)).isEqualTo(":28C:11/1");
        assertThat(lines.get(3)).matches(":60F:C261031EGP\\d+,\\d{2}");
        long balance = GeneratorFixtures.minor(lines.get(3).substring(15).replace(',', '.'));
        long opening = balance;
        List<String> refs = new ArrayList<>();
        for (int i = 4; i < lines.size() - 2; i += 2) {
            Matcher m = LINE61.matcher(lines.get(i));
            assertThat(m.matches()).as(lines.get(i)).isTrue();
            assertThat(lines.get(i + 1)).startsWith(":86:").hasSizeLessThanOrEqualTo(4 + 65);
            long amount = GeneratorFixtures.minor(m.group(4).replace(',', '.'));
            balance += m.group(3).equals("C") ? amount : -amount;
            refs.add(m.group(6));
        }
        assertThat(lines.get(lines.size() - 2)).isEqualTo(":62F:C261130EGP" + Amounts.mt940(balance));
        assertThat(refs).contains("SH-20261101", "SH-20261108", "SH-20261115", "XFER-20261112", "NONREF");
        for (ProviderStatement s : r.world().statements()) {
            if (s.providerCode().equals("SHIPHUB") && !s.statementRef().equals("SH-20261122")) {
                assertThat(text).contains("C" + Amounts.mt940(s.netMinor()) + "NTRF" + s.statementRef());
            }
        }
        assertThat(opening).isEqualTo(r.world().goLive().tb("1120").debitMinor());
    }

    @ParameterizedTest(name = "heldOut={0}")
    @ValueSource(booleans = {false, true})
    void goLiveItemsTieToTheOpeningTrialBalance(boolean heldOut) {
        Rendered r = GeneratorFixtures.get(heldOut);
        Map<String, long[]> tb = new HashMap<>();
        long debits = 0;
        long credits = 0;
        List<CSVRecord> rows = GeneratorFixtures.csv(r.files().get(WorldFiles.OPENING_TB));
        assertThat(rows.get(0).values()).containsExactly("account_code", "account_name", "debit", "credit");
        for (CSVRecord row : rows.subList(1, rows.size())) {
            long d = GeneratorFixtures.minor(row.get(2));
            long c = GeneratorFixtures.minor(row.get(3));
            tb.put(row.get(0), new long[] {d, c});
            debits += d;
            credits += c;
        }
        assertThat(debits).isEqualTo(credits);
        assertThat(tb).containsOnlyKeys("1110", "1120", "1200", "1210", "2100", "3900");
        long pending = 0;
        List<CSVRecord> items = GeneratorFixtures.csv(r.files().get(WorldFiles.OPENING_PENDING_COD));
        for (CSVRecord row : items.subList(1, items.size())) {
            assertThat(row.get(0)).isEqualTo("1200");
            assertThat(LocalDate.parse(row.get(4))).isBefore(GeneratorConfig.CUT_OVER);
            pending += GeneratorFixtures.minor(row.get(5));
        }
        assertThat(tb.get("1200")[0]).isEqualTo(pending);
        List<CSVRecord> remit = GeneratorFixtures.csv(r.files().get(WorldFiles.OPENING_REMITTANCE));
        assertThat(remit).hasSize(2);
        assertThat(remit.get(1).get(2)).isEqualTo("SWF-2026-09");
        assertThat(tb.get("1210")[0]).isEqualTo(GeneratorFixtures.minor(remit.get(1).get(6)))
                .isEqualTo(r.world().statement("SWIFT", "SWF-2026-09", 1).netMinor());
        List<CSVRecord> banks = GeneratorFixtures.csv(r.files().get(WorldFiles.OPENING_BANKS));
        assertThat(tb.get("1110")[0]).isEqualTo(GeneratorFixtures.minor(banks.get(1).get(4)))
                .isEqualTo(pcb(r.files().get("pcb-statement-2026-11.xlsx")).openingMinor());
        assertThat(tb.get("1120")[0]).isEqualTo(GeneratorFixtures.minor(banks.get(2).get(4)));
        assertThat(tb.get("2100")).containsExactly(0, 0);
        assertThat(tb.get("3900")[1]).isEqualTo(debits);
    }
}
