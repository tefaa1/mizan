package app.mizan.seed.generator;

import app.mizan.seed.generator.GeneratedWorld.BankLine;
import app.mizan.seed.generator.GeneratedWorld.BankStatement;
import app.mizan.seed.generator.GeneratedWorld.ProviderStatement;
import app.mizan.seed.generator.GeneratorConfig.RushProfile;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The month-end rush (docs/spec/r3.md 9.2): the webhooks of 1-2 December and Delta Trust Bank's MT940 of those days.
 * Orders start at {@code #SB20001}, above every number the R2 seed steps use (r3.md's {@code #SB8435} was taken by the
 * own-rider orders of R2a).
 */
public record RushPack(RushProfile profile, GeneratedWorld world, BankStatement bank) {

    public static final int FIRST_ORDER_NUMBER = 20_001;
    public static final String WEBHOOKS = "rush/webhooks-2026-12-01.jsonl";
    public static final String BANK = "rush/dtb-statement-2026-12-02.mt940";

    static RushPack build(RushProfile profile) {
        GeneratedWorld demo = WorldGenerator.generate(GeneratorConfig.defaults());
        return new RushPack(profile, WorldGenerator.rush(profile.orders(), FIRST_ORDER_NUMBER), dtb(demo));
    }

    private static BankStatement dtb(GeneratedWorld demo) {
        BankStatement nov = demo.bank("DTB-EGP");
        ProviderStatement week = demo.statement("SHIPHUB", "SH-20261122", 1);
        LocalDate d1 = LocalDate.of(2026, 12, 1);
        LocalDate d2 = LocalDate.of(2026, 12, 2);
        long afterCredit = nov.closingMinor() + week.netMinor();
        List<BankLine> lines = List.of(
                new BankLine(1, d1, d1, "SHIPHUB EGYPT SETTLEMENT " + week.statementRef(), week.statementRef(),
                        week.netMinor(), afterCredit, "REMITTANCE", List.of(week.statementKey()),
                        "DTB_SHIPHUB_EXACT_REF"),
                new BankLine(2, d2, d2, "INCOMING TRANSFER FEE", null, -2_500, afterCredit - 2_500, "BANK_CHARGES",
                        List.of(), "DTB_TRANSFER_FEE"));
        return new BankStatement(nov.moneyAccountCode(), nov.ledgerAccountCode(), nov.bankNameEn(), nov.bankNameAr(),
                nov.accountNumber(), "DTB-RUSH-20261202", "MT940", BANK, "RUSH", d1, d2, GeneratorConfig.MONTH_END,
                nov.closingMinor(), afterCredit - 2_500, lines);
    }

    /** Both files (relative path -> bytes). */
    public Map<String, byte[]> render() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(WEBHOOKS, WorldFiles.webhooks(world));
        files.put(BANK, StatementWriters.render(bank));
        return files;
    }
}
