package app.mizan.intake.internal.template;

import app.mizan.intake.AdjustmentKind;
import app.mizan.intake.LineType;
import app.mizan.intake.OpenItemType;
import app.mizan.intake.RemittanceStatus;
import app.mizan.intake.ResponseDecision;
import app.mizan.intake.ReturnReason;
import app.mizan.intake.StatementKind;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Checks a {@link TemplateDsl} against the statement kind it is for (docs/spec/intake.md section 6.7, "kind rules"):
 * fields, value maps, defaults, statement values and totals must belong to the kind, and the kind's required fields
 * must be provided. The checks against a file (headers exist verbatim, sheets and cells exist) run in the mapper.
 */
public final class TemplateDslRules {

    /**
     * One problem of a template.
     *
     * @param path    JSON path in the DSL document, e.g. {@code columns[3].field}
     * @param message what is wrong, for the mapper
     */
    public record Problem(String path, String message) {
    }

    /**
     * STATUS codes a value map may name besides {@link RemittanceStatus}: each sets status RETURNED and implies a
     * {@link ReturnReason} (a non-blank RETURN_REASON cell wins), for layouts that print one combined status.
     */
    public static final Map<String, ReturnReason> RETURNED_WITH_REASON = Map.of(
            "RETURNED_REFUSED", ReturnReason.REFUSED,
            "RETURNED_UNREACHABLE", ReturnReason.UNREACHABLE);

    private TemplateDslRules() {
    }

    /** Every problem of {@code dsl} for {@code kind}; empty when the template is valid for the kind. */
    public static List<Problem> check(StatementKind kind, TemplateDsl dsl) {
        List<Problem> problems = new ArrayList<>();
        if (!kind.supportedInR1()) {
            problems.add(new Problem("kind", kind + " statements are not supported in this release"));
            return problems;
        }
        if (dsl.format() == FileFormat.MT940 || dsl.format() == FileFormat.CAMT053) {
            if (kind != StatementKind.BANK) {
                problems.add(new Problem("format", dsl.format() + " is a bank statement format, not " + kind));
            }
            return problems;
        }

        List<TemplateDsl.ColumnBinding> columns = dsl.columns();
        for (int i = 0; i < columns.size(); i++) {
            CanonicalField field = columns.get(i).field();
            if (!field.appliesTo(kind)) {
                problems.add(new Problem("columns[" + i + "].field", field + " is not a field of " + kind + " lines"));
            }
        }
        dsl.defaults().forEach((field, value) -> {
            String path = "defaults." + field;
            if (!field.appliesTo(kind)) {
                problems.add(new Problem(path, field + " is not a field of " + kind + " lines"));
            } else if (field.type() == ValueType.CODE) {
                checkCode(kind, field, value, path, problems);
            }
        });
        dsl.valueMaps().forEach((field, map) -> {
            String path = "valueMaps." + field;
            if (!field.appliesTo(kind)) {
                problems.add(new Problem(path, field + " is not a field of " + kind + " lines"));
            } else if (field.type() != ValueType.CODE) {
                problems.add(new Problem(path, "Value maps apply to code fields; " + field + " is " + field.type()));
            } else {
                map.forEach((printed, code) -> checkCode(kind, field, code, path + "." + printed, problems));
            }
        });

        requireFields(kind, dsl, problems);
        checkStatementFields(kind, dsl, problems);
        checkTotals(kind, dsl, problems);
        checkDataColumns(dsl, problems);
        return problems;
    }

    private static void requireFields(StatementKind kind, TemplateDsl dsl, List<Problem> problems) {
        switch (kind) {
            case REMITTANCE -> {
                requireOneOf(dsl, problems, CanonicalField.AWB, CanonicalField.ORDER_NUMBER);
                requireOneOf(dsl, problems, CanonicalField.NET_AMOUNT, CanonicalField.COD_AMOUNT);
            }
            case BANK -> {
                requireOneOf(dsl, problems, CanonicalField.BOOKING_DATE, CanonicalField.VALUE_DATE);
                boolean split = dsl.provides(CanonicalField.DEBIT) || dsl.provides(CanonicalField.CREDIT);
                boolean debitCredit = dsl.numbers().sign() == TemplateDsl.NumberFormat.SignConvention.DEBIT_CREDIT;
                if (split || debitCredit) {
                    require(dsl, problems, CanonicalField.DEBIT);
                    require(dsl, problems, CanonicalField.CREDIT);
                    if (!debitCredit) {
                        problems.add(new Problem("numbers.sign",
                                "DEBIT and CREDIT columns need the DEBIT_CREDIT sign convention"));
                    }
                    if (dsl.provides(CanonicalField.AMOUNT)) {
                        problems.add(new Problem("columns", "Bind either AMOUNT or DEBIT and CREDIT, not both"));
                    }
                } else {
                    require(dsl, problems, CanonicalField.AMOUNT);
                }
            }
            case COURIER_RESPONSE -> {
                require(dsl, problems, CanonicalField.AWB);
                require(dsl, problems, CanonicalField.ACCEPTED_AMOUNT);
                if (!dsl.provides(CanonicalField.DECISION)) {
                    // The decision is then derived from the amounts (CourierResponseLine).
                    require(dsl, problems, CanonicalField.CLAIMED_AMOUNT);
                }
            }
            case OPENING_TB -> {
                require(dsl, problems, CanonicalField.ACCOUNT_CODE);
                require(dsl, problems, CanonicalField.DEBIT);
                require(dsl, problems, CanonicalField.CREDIT);
            }
            case OPENING_ITEMS -> {
                require(dsl, problems, CanonicalField.ACCOUNT_CODE);
                require(dsl, problems, CanonicalField.AMOUNT);
                require(dsl, problems, CanonicalField.ITEM_TYPE);
            }
            case CARD -> {
                requireOneOf(dsl, problems, CanonicalField.BOOKING_DATE, CanonicalField.VALUE_DATE);
                requireOneOf(dsl, problems, CanonicalField.AMOUNT, CanonicalField.DEBIT);
            }
            case CASH_COUNT -> {
                require(dsl, problems, CanonicalField.DENOMINATION);
                require(dsl, problems, CanonicalField.QUANTITY);
            }
            case PAYROLL -> {
                require(dsl, problems, CanonicalField.COST_CENTER);
                require(dsl, problems, CanonicalField.GROSS_AMOUNT);
                require(dsl, problems, CanonicalField.NET_AMOUNT);
            }
            case BALANCE_REPORT -> {
                requireOneOf(dsl, problems, CanonicalField.AWB, CanonicalField.ORDER_NUMBER);
                require(dsl, problems, CanonicalField.AMOUNT);
            }
            case STOCK_SNAPSHOT -> {
                require(dsl, problems, CanonicalField.SKU);
                require(dsl, problems, CanonicalField.QTY_ON_HAND);
            }
            case ISSUED_DOCUMENTS -> {
                require(dsl, problems, CanonicalField.DOCUMENT_UUID);
                require(dsl, problems, CanonicalField.TOTAL_AMOUNT);
            }
            case AD_SPEND -> {
                require(dsl, problems, CanonicalField.CAMPAIGN);
                require(dsl, problems, CanonicalField.AMOUNT);
            }
            case WALLET, PAYOUT, MARKETPLACE -> require(dsl, problems, CanonicalField.LINE_TYPE);
        }
    }

    private static void checkStatementFields(StatementKind kind, TemplateDsl dsl, List<Problem> problems) {
        Set<StatementField> bankOnly = EnumSet.of(StatementField.ACCOUNT_REF, StatementField.OPENING_BALANCE,
                StatementField.CLOSING_BALANCE);
        for (StatementField field : dsl.statement().keySet()) {
            if (bankOnly.contains(field) && !EnumSet.of(StatementKind.BANK, StatementKind.CARD, StatementKind.WALLET,
                    StatementKind.CASH_COUNT).contains(kind)) {
                problems.add(new Problem("statement." + field, field + " applies to BANK, CARD and WALLET statements only"));
            }
        }
        if (!EnumSet.of(StatementKind.BANK, StatementKind.CARD, StatementKind.CASH_COUNT).contains(kind)
                && !dsl.statement().containsKey(StatementField.STATEMENT_REF)) {
            problems.add(new Problem("statement.STATEMENT_REF",
                    "Say where the statement ref is (a cell, a label, a column, the file name or a constant)"));
        }
        if (kind == StatementKind.BANK && !dsl.statement().containsKey(StatementField.STATEMENT_REF)
                && !dsl.statement().containsKey(StatementField.ACCOUNT_REF)) {
            problems.add(new Problem("statement.ACCOUNT_REF",
                    "A bank statement without a statement ref needs the account (the ref is account:period)"));
        }
    }

    private static void checkTotals(StatementKind kind, TemplateDsl dsl, List<Problem> problems) {
        Set<DeclaredTotal> allowed = switch (kind) {
            case REMITTANCE -> EnumSet.of(DeclaredTotal.LINE_COUNT, DeclaredTotal.COD_TOTAL, DeclaredTotal.FEES_TOTAL,
                    DeclaredTotal.DELIVERY_FEE_TOTAL, DeclaredTotal.COD_FEE_TOTAL, DeclaredTotal.RETURN_FEE_TOTAL,
                    DeclaredTotal.REFUSAL_FEE_TOTAL, DeclaredTotal.WEIGHT_SURCHARGE_TOTAL,
                    DeclaredTotal.OTHER_FEE_TOTAL, DeclaredTotal.VAT_TOTAL, DeclaredTotal.NET_TOTAL);
            case BANK, OPENING_TB -> EnumSet.of(DeclaredTotal.LINE_COUNT, DeclaredTotal.DEBIT_TOTAL,
                    DeclaredTotal.CREDIT_TOTAL);
            case COURIER_RESPONSE -> EnumSet.of(DeclaredTotal.LINE_COUNT, DeclaredTotal.CLAIMED_TOTAL,
                    DeclaredTotal.ACCEPTED_TOTAL);
            case CARD -> EnumSet.of(DeclaredTotal.LINE_COUNT, DeclaredTotal.DEBIT_TOTAL, DeclaredTotal.CREDIT_TOTAL,
                    DeclaredTotal.NET_TOTAL);
            default -> EnumSet.of(DeclaredTotal.LINE_COUNT, DeclaredTotal.NET_TOTAL);
        };
        for (DeclaredTotal total : dsl.totals().keySet()) {
            if (!allowed.contains(total)) {
                problems.add(new Problem("totals." + total, total + " is not a total of " + kind + " statements"));
            }
        }
    }

    private static void checkDataColumns(TemplateDsl dsl, List<Problem> problems) {
        Map<String, ValueSource> sources = new java.util.LinkedHashMap<>();
        dsl.statement().forEach((field, source) -> sources.put("statement." + field, source));
        dsl.totals().forEach((total, source) -> sources.put("totals." + total, source));
        sources.forEach((path, source) -> {
            if (source instanceof ValueSource.DataColumn column && column.field() != null
                    && dsl.binding(column.field()) == null) {
                problems.add(new Problem(path + ".field", column.field() + " is not bound to a column"));
            }
        });
    }

    private static void checkCode(StatementKind kind, CanonicalField field, String code, String path,
            List<Problem> problems) {
        Set<String> allowed = switch (field) {
            case STATUS -> union(names(RemittanceStatus.values()), RETURNED_WITH_REASON.keySet());
            case RETURN_REASON -> names(ReturnReason.values());
            case ADJUSTMENT_KIND -> names(AdjustmentKind.values());
            case LINE_TYPE -> kind.lineTypes().stream().map(LineType::name).collect(Collectors.toSet());
            case DECISION -> names(ResponseDecision.values());
            case ITEM_TYPE -> names(OpenItemType.values());
            default -> null;
        };
        if (allowed != null && !allowed.contains(code)) {
            problems.add(new Problem(path, code + " is not one of " + allowed.stream().sorted().toList()));
        }
    }

    private static void require(TemplateDsl dsl, List<Problem> problems, CanonicalField field) {
        if (!dsl.provides(field)) {
            problems.add(new Problem("columns", "Bind a column (or set a default) for " + field));
        }
    }

    private static void requireOneOf(TemplateDsl dsl, List<Problem> problems, CanonicalField... fields) {
        for (CanonicalField field : fields) {
            if (dsl.provides(field)) {
                return;
            }
        }
        problems.add(new Problem("columns", "Bind a column for one of " + Arrays.toString(fields)));
    }

    private static Set<String> names(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).collect(Collectors.toSet());
    }

    private static Set<String> union(Set<String> first, Set<String> second) {
        Set<String> all = new HashSet<>(first);
        all.addAll(second);
        return all;
    }
}
