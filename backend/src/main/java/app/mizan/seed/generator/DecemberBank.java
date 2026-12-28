package app.mizan.seed.generator;

import app.mizan.seed.generator.GeneratedWorld.BankLine;
import app.mizan.seed.generator.GeneratedWorld.BankStatement;
import app.mizan.seed.generator.GeneratedWorld.ProviderStatement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Hero data of feature B (docs/spec/r3.md 5.8): Pyramid Commercial Bank's 1-2 December statement, which continues the
 * November closing and leaves the leftovers the match suggestions work on.
 */
public final class DecemberBank {

    public static final String FILE = "pcb-statement-2026-12-02.xlsx";

    private DecemberBank() {
    }

    public static BankStatement statement(GeneratedWorld w) {
        BankStatement nov = w.bank("PCB-EGP");
        List<ProviderStatement> nile = w.statements().stream().filter(s -> s.providerCode().equals("NILE")).toList();
        ProviderStatement second = nile.get(WorldGenerator.NILE_AMBIGUOUS_B);
        ProviderStatement hard = nile.get(WorldGenerator.NILE_HARD);
        LocalDate d1 = LocalDate.of(2026, 12, 1);
        LocalDate d2 = LocalDate.of(2026, 12, 2);
        List<BankLine> lines = new ArrayList<>();
        add(lines, nov.closingMinor(), d1, "تحويل وارد - سداد كشفي نايل إكسبريس عن ١٨-١٩ نوفمبر و٢٦-٣٠ نوفمبر",
                second.netMinor() + hard.netMinor(), "REMITTANCE", List.of(second.statementKey(), hard.statementKey()),
                "PCB_DEC_NILE_NAMED_PERIODS");
        add(lines, nov.closingMinor(), d2, "إيداع نقدي - فرع المعادي", 125_000, "OTHER", List.of(),
                "PCB_DEC_CASH_DEPOSIT_UNSOLVABLE");
        add(lines, nov.closingMinor(), d2, "عمولة تحويل وارد", -1_000, "BANK_CHARGES", List.of(),
                "PCB_DEC_TRANSFER_COMMISSION");
        return new BankStatement(nov.moneyAccountCode(), nov.ledgerAccountCode(), nov.bankNameEn(), nov.bankNameAr(),
                nov.accountNumber(), "PCB-2026-12-02", "PCB_XLSX", FILE, "TOUR_SAMPLE", d1, d2,
                GeneratorConfig.MONTH_END, nov.closingMinor(), lines.getLast().balanceAfterMinor(), lines);
    }

    private static void add(List<BankLine> lines, long opening, LocalDate date, String narration, long amount,
                            String category, List<String> settles, String role) {
        long before = lines.isEmpty() ? opening : lines.getLast().balanceAfterMinor();
        lines.add(new BankLine(lines.size() + 1, date, date, narration, null, amount, before + amount, category,
                settles, role));
    }
}
