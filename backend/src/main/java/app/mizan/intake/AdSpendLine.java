package app.mizan.intake;

import java.time.LocalDate;

/** One day and campaign of an ad platform's spend report (r2c 3.3); {@code amountMinor} = the spend (positive). */
public record AdSpendLine(int lineNo, LocalDate spendDate, String platform, String campaign, String channel,
        long spendMinor, String currency) implements R2Line {

    public AdSpendLine {
        Lines.requireLineNo(lineNo);
        Lines.requireCurrency(currency);
        Lines.requireText(campaign, "campaign");
        Lines.requireNotNegative(spendMinor, "spendMinor");
    }

    @Override
    public LineType lineType() {
        return LineType.SPEND;
    }

    @Override
    public long amountMinor() {
        return spendMinor;
    }

    @Override
    public LocalDate txnDate() {
        return spendDate;
    }

    @Override
    public String reference() {
        return campaign;
    }

    @Override
    public String description() {
        return platform;
    }

    @Override
    public StatementKind kind() {
        return StatementKind.AD_SPEND;
    }

    @Override
    public String baseKey() {
        return "SPEND:" + spendDate + ":" + platform + ":" + campaign + ":" + channel;
    }
}
