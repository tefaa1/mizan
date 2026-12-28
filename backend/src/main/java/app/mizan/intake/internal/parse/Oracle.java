package app.mizan.intake.internal.parse;

import app.mizan.intake.BankLine;
import app.mizan.intake.CanonicalLine;
import app.mizan.intake.CourierResponseLine;
import app.mizan.intake.FeeType;
import app.mizan.intake.ImportFileState;
import app.mizan.intake.LineType;
import app.mizan.intake.OpeningTbLine;
import app.mizan.intake.OracleMethod;
import app.mizan.intake.PayoutLine;
import app.mizan.intake.RemittanceLine;
import app.mizan.intake.WalletLine;
import app.mizan.intake.StatementKind;
import app.mizan.intake.internal.parse.ParseResult.ParsedLine;
import app.mizan.intake.internal.template.CanonicalField;
import app.mizan.intake.internal.template.DeclaredTotal;
import app.mizan.intake.internal.template.TemplateDsl;
import app.mizan.intake.internal.template.ValueType;
import app.mizan.intake.web.ImportFileDtos.OracleReportView;
import app.mizan.intake.web.ImportFileDtos.OracleTierView;
import app.mizan.intake.web.ImportFileDtos.TotalCheckView;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The oracle (docs/spec/intake.md section 5): decides whether parsed lines are the statement. Tiers in
 * {@link OracleMethod} order, the first that applies and passes decides; totals compare exactly in minor units.
 */
public final class Oracle {

    /** Finds the published bank credits that could pay a remittance (tier 2); the pipeline queries the database. */
    @FunctionalInterface
    public interface BankCredits {

        /** Ids of the unused CREDIT lines of the entity with this currency and amount dated in [from, to]. */
        List<UUID> find(String currency, long amountMinor, LocalDate from, LocalDate to);

        BankCredits NONE = (currency, amount, from, to) -> List.of();
    }

    /** Adds business days to a date (tier 2's window of 10 business days). */
    @FunctionalInterface
    public interface Calendar {

        LocalDate addBusinessDays(LocalDate date, int days);
    }

    /**
     * The verdict.
     *
     * @param outcome  VERIFIED, UNVERIFIED or REJECTED
     * @param method   the deciding tier, null when REJECTED
     * @param computed every total of the kind computed from the lines
     */
    public record Result(ImportFileState outcome, OracleMethod method, OracleReportView report,
            Map<DeclaredTotal, Long> declared, Map<DeclaredTotal, Long> computed, UUID bankLineId) {

        public boolean passed() {
            return outcome != ImportFileState.REJECTED;
        }
    }

    private Oracle() {
    }

    public static Result evaluate(StatementKind kind, TemplateDsl dsl, ParseResult parse, BankCredits credits,
            Calendar calendar) {
        List<CanonicalLine> lines = parse.canonicalLines();
        Map<DeclaredTotal, Long> computed = computedTotals(kind, lines);
        Map<DeclaredTotal, Long> declared = parse.declared();
        List<OracleTierView> tiers = new ArrayList<>();
        List<TotalCheckView> totals = new ArrayList<>();
        boolean allMatch = true;
        boolean amountDeclared = false;
        for (Map.Entry<DeclaredTotal, Long> entry : declared.entrySet()) {
            long value = computed.getOrDefault(entry.getKey(), 0L);
            boolean matches = entry.getValue() == value;
            allMatch &= matches;
            if (entry.getKey().type() == ValueType.AMOUNT) {
                amountDeclared = true;
            }
            totals.add(new TotalCheckView(entry.getKey(), entry.getValue(), value, matches));
        }
        Long opening = parse.values().openingBalanceMinor();
        Long closing = parse.values().closingBalanceMinor();
        boolean balancePair = (kind == StatementKind.BANK || kind == StatementKind.CARD || kind == StatementKind.WALLET)
                && opening != null && closing != null;
        long movement = lines.stream().mapToLong(CanonicalLine::amountMinor).sum();
        boolean continuity = !balancePair || opening + movement == closing;
        boolean golive = kind == StatementKind.OPENING_TB || kind == StatementKind.OPENING_ITEMS;

        Integer identityChecked = null;
        Integer identityFailed = null;
        List<Integer> failedRows = List.of();
        UUID bankLine = null;
        OracleMethod method = null;
        ImportFileState outcome = ImportFileState.REJECTED;

        // tier 1
        boolean computedKind = computedKind(kind);
        boolean t1Applies = !golive && !computedKind && (amountDeclared || balancePair);
        boolean t1Passes = t1Applies && allMatch && continuity;
        tiers.add(new OracleTierView(OracleMethod.SUMMARY_TOTALS, t1Applies, t1Passes, t1Applies
                ? (allMatch ? "Every declared total matches" : "A declared total differs")
                        + (balancePair ? continuity ? "; balances continue" : "; opening + movements <> closing" : "")
                : "The file declares no amount total"));
        if (t1Passes) {
            method = OracleMethod.SUMMARY_TOTALS;
            outcome = ImportFileState.VERIFIED;
        }

        // tier 2
        LocalDate statementDate = parse.values().statementDate();
        Long declaredCount = declared.get(DeclaredTotal.LINE_COUNT);
        boolean t2Candidate = method == null && kind == StatementKind.REMITTANCE && declaredCount != null
                && declaredCount == lines.size() && statementDate != null;
        boolean t2Applies = false;
        boolean t2Passes = false;
        String t2Detail = kind == StatementKind.REMITTANCE ? "No declared line count that matches" : "Remittances only";
        if (t2Candidate) {
            long net = computed.getOrDefault(DeclaredTotal.NET_TOTAL, 0L);
            String currency = lines.isEmpty() ? parse.values().currency() : lines.getFirst().currency();
            List<UUID> candidates = credits.find(currency, net, statementDate,
                    calendar.addBusinessDays(statementDate, 10));
            t2Applies = candidates.size() <= 1;
            t2Passes = candidates.size() == 1;
            t2Detail = switch (candidates.size()) {
                case 0 -> "No bank credit of the net within 10 business days";
                case 1 -> "One bank credit of the net";
                default -> candidates.size() + " bank credits of the net: ambiguous";
            };
            if (t2Passes) {
                bankLine = candidates.getFirst();
                method = OracleMethod.BANK_CREDIT_AND_COUNT;
                outcome = ImportFileState.VERIFIED;
            }
        } else if (method != null) {
            t2Detail = "Not needed";
        }
        tiers.add(new OracleTierView(OracleMethod.BANK_CREDIT_AND_COUNT, t2Applies, t2Passes, t2Detail));

        // tier 3
        boolean t3Applies = !golive && switch (kind) {
            case REMITTANCE -> dsl != null && dsl.binding(CanonicalField.COD_AMOUNT) != null
                    && dsl.binding(CanonicalField.NET_AMOUNT) != null;
            case COURIER_RESPONSE -> true;
            case BANK, WALLET -> dsl != null && dsl.binding(CanonicalField.BALANCE_AFTER) != null;
            case PAYOUT -> true;
            default -> false;
        };
        boolean t3Passes = false;
        if (t3Applies) {
            List<Integer> failures = new ArrayList<>();
            int checked = 0;
            Long previous = opening;
            for (ParsedLine parsed : parse.lines()) {
                CanonicalLine line = parsed.line();
                Boolean holds = switch (line) {
                    case RemittanceLine r -> r.lineType() == LineType.PARCEL ? r.netMinor() == r.identityNetMinor() : null;
                    case CourierResponseLine c -> c.identityHolds();
                    case BankLine b -> {
                        Boolean ok = previous == null || b.balanceAfterMinor() == null ? null
                                : previous + b.amountMinor() == b.balanceAfterMinor();
                        previous = b.balanceAfterMinor();
                        yield ok;
                    }
                    case WalletLine w -> {
                        Boolean ok = previous == null || w.balanceAfterMinor() == null ? null
                                : previous + w.amountMinor() == w.balanceAfterMinor();
                        previous = w.balanceAfterMinor();
                        yield ok;
                    }
                    case PayoutLine p -> p.identityHolds();
                    default -> null;
                };
                if (holds == null) {
                    continue;
                }
                checked++;
                if (!holds) {
                    failures.add(parsed.sourceRow());
                }
            }
            identityChecked = checked;
            identityFailed = failures.size();
            failedRows = failures.subList(0, Math.min(50, failures.size()));
            t3Passes = checked > 0 && failures.size() <= Math.floorDiv(checked * 5, 1000);
            if (method == null && t3Passes) {
                method = OracleMethod.ROW_IDENTITY;
                outcome = ImportFileState.UNVERIFIED;
            }
        }
        tiers.add(new OracleTierView(OracleMethod.ROW_IDENTITY, t3Applies, t3Passes, t3Applies
                ? "Row identity holds on " + (identityChecked - identityFailed) + " of " + identityChecked + " rows"
                : "No row identity for this layout"));

        // computed (internal statements: the total is the sum of the lines)
        boolean computedPasses = computedKind && allMatch && !lines.isEmpty();
        if (computedPasses && method == null) {
            method = OracleMethod.COMPUTED;
            outcome = ImportFileState.VERIFIED;
        }

        // go-live
        boolean t4Passes = false;
        if (golive) {
            t4Passes = allMatch && (kind != StatementKind.OPENING_TB
                    || computed.get(DeclaredTotal.DEBIT_TOTAL).equals(computed.get(DeclaredTotal.CREDIT_TOTAL)));
            if (t4Passes) {
                method = OracleMethod.GOLIVE_TIE_OUT;
                outcome = ImportFileState.VERIFIED;
            }
        }
        tiers.add(new OracleTierView(OracleMethod.GOLIVE_TIE_OUT, golive, t4Passes, golive
                ? (t4Passes ? "Structure valid; amounts tie out at go-live" : "Debits and credits differ")
                : "Go-live files only"));
        tiers.add(new OracleTierView(OracleMethod.COMPUTED, computedKind, computedPasses, computedKind
                ? (computedPasses ? "Totals recomputed from the lines" : "A declared total differs or the file is empty")
                : "Internal statements only"));

        String badge = switch (method == null ? "NONE" : method.name()) {
            case "SUMMARY_TOTALS" -> "Summary totals match";
            case "BANK_CREDIT_AND_COUNT" -> "Verified: bank credit of "
                    + statementDate.format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)) + " and "
                    + lines.size() + " rows";
            case "ROW_IDENTITY" -> "Unverified: row identity on " + (identityChecked - identityFailed) + " of "
                    + identityChecked + " rows, spot check required";
            case "GOLIVE_TIE_OUT" -> "Verified: go-live structure, tied out at go-live";
            case "COMPUTED" -> "Verified: internal statement, totals computed from " + lines.size() + " rows";
            default -> "Rejected: no oracle tier passed";
        };
        OracleReportView report = new OracleReportView(outcome, method, badge, tiers, totals, identityChecked,
                identityFailed, failedRows, bankLine);
        return new Result(outcome, method, report, declared, computed, bankLine);
    }

    /** Every total of the kind computed from the lines (docs/spec/intake.md 5.1). */
    public static Map<DeclaredTotal, Long> computedTotals(StatementKind kind, List<CanonicalLine> lines) {
        Map<DeclaredTotal, Long> totals = new EnumMap<>(DeclaredTotal.class);
        totals.put(DeclaredTotal.LINE_COUNT, (long) lines.size());
        switch (kind) {
            case REMITTANCE -> {
                long cod = 0;
                long fees = 0;
                long vat = 0;
                long net = 0;
                Map<FeeType, Long> byType = new EnumMap<>(FeeType.class);
                for (CanonicalLine line : lines) {
                    RemittanceLine r = (RemittanceLine) line;
                    cod += r.codMinor();
                    fees += r.feesTotalMinor();
                    vat += r.vatMinor();
                    net += r.netMinor();
                    r.fees().forEach((type, amount) -> byType.merge(type, amount, Long::sum));
                }
                totals.put(DeclaredTotal.COD_TOTAL, cod);
                totals.put(DeclaredTotal.FEES_TOTAL, fees);
                totals.put(DeclaredTotal.VAT_TOTAL, vat);
                totals.put(DeclaredTotal.NET_TOTAL, net);
                totals.put(DeclaredTotal.DELIVERY_FEE_TOTAL, byType.getOrDefault(FeeType.DELIVERY, 0L));
                totals.put(DeclaredTotal.COD_FEE_TOTAL, byType.getOrDefault(FeeType.COD_COLLECTION, 0L));
                totals.put(DeclaredTotal.RETURN_FEE_TOTAL, byType.getOrDefault(FeeType.RETURN, 0L));
                totals.put(DeclaredTotal.REFUSAL_FEE_TOTAL, byType.getOrDefault(FeeType.REFUSAL, 0L));
                totals.put(DeclaredTotal.WEIGHT_SURCHARGE_TOTAL, byType.getOrDefault(FeeType.WEIGHT_SURCHARGE, 0L));
                totals.put(DeclaredTotal.OTHER_FEE_TOTAL, byType.getOrDefault(FeeType.OTHER, 0L));
            }
            case BANK, CARD -> {
                if (kind == StatementKind.CARD) {
                    totals.put(DeclaredTotal.NET_TOTAL, lines.stream().mapToLong(CanonicalLine::amountMinor).sum());
                }
                long debit = 0;
                long credit = 0;
                for (CanonicalLine line : lines) {
                    if (line.amountMinor() < 0) {
                        debit -= line.amountMinor();
                    } else {
                        credit += line.amountMinor();
                    }
                }
                totals.put(DeclaredTotal.DEBIT_TOTAL, debit);
                totals.put(DeclaredTotal.CREDIT_TOTAL, credit);
            }
            case COURIER_RESPONSE -> {
                long claimed = 0;
                long accepted = 0;
                for (CanonicalLine line : lines) {
                    CourierResponseLine c = (CourierResponseLine) line;
                    claimed += c.claimedMinor();
                    accepted += c.acceptedMinor();
                }
                totals.put(DeclaredTotal.CLAIMED_TOTAL, claimed);
                totals.put(DeclaredTotal.ACCEPTED_TOTAL, accepted);
            }
            case OPENING_TB -> {
                long debit = 0;
                long credit = 0;
                for (CanonicalLine line : lines) {
                    OpeningTbLine t = (OpeningTbLine) line;
                    debit += t.debitMinor();
                    credit += t.creditMinor();
                }
                totals.put(DeclaredTotal.DEBIT_TOTAL, debit);
                totals.put(DeclaredTotal.CREDIT_TOTAL, credit);
            }
            case OPENING_ITEMS -> {
            }
            default -> totals.put(DeclaredTotal.NET_TOTAL, lines.stream().mapToLong(CanonicalLine::amountMinor).sum());
        }
        return totals;
    }

    /** The net the statement declares (docs/spec/intake.md 3.2), or null. */
    public static Long declaredNet(StatementKind kind, Map<DeclaredTotal, Long> declared, Long opening, Long closing) {
        return switch (kind) {
            case REMITTANCE -> declared.get(DeclaredTotal.NET_TOTAL);
            case BANK, CARD, WALLET -> opening != null && closing != null ? closing - opening
                    : declared.get(DeclaredTotal.NET_TOTAL);
            case COURIER_RESPONSE -> declared.get(DeclaredTotal.ACCEPTED_TOTAL);
            case OPENING_TB -> declared.containsKey(DeclaredTotal.DEBIT_TOTAL) && declared.containsKey(DeclaredTotal.CREDIT_TOTAL)
                    ? declared.get(DeclaredTotal.DEBIT_TOTAL) - declared.get(DeclaredTotal.CREDIT_TOTAL) : null;
            case OPENING_ITEMS -> null;
            default -> declared.get(DeclaredTotal.NET_TOTAL);
        };
    }

    /** Internal statements verified by recomputation (r2a 2.8 COMPUTED): their declared totals, if any, must match. */
    public static boolean computedKind(StatementKind kind) {
        return switch (kind) {
            case CASH_COUNT, PAYROLL, STOCK_SNAPSHOT, ISSUED_DOCUMENTS, AD_SPEND, BALANCE_REPORT -> true;
            default -> false;
        };
    }
}
