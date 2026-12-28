package app.mizan.ledger.internal.golive;

import app.mizan.ledger.GoLiveApproved;
import app.mizan.ledger.OpenItemKeys;
import app.mizan.ledger.Side;
import app.mizan.ledger.web.TieOutCheckDto;
import app.mizan.ledger.web.TieOutKind;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * The go-live tie-outs (docs/spec/ledger.md 11.3) and the frozen opening lines (11.4 step 3). Pure: everything comes
 * from {@link GoLiveData}.
 */
public final class TieOuts {

    /** Item line types that open items on a control account. */
    static final Set<String> CONTROL_ITEM_TYPES = Set.of("PENDING_COD", "REMITTANCE_IN_TRANSIT", "PROVIDER_PAYABLE");

    private TieOuts() {
    }

    /** True when every blocking check passed. */
    public static boolean passed(List<TieOutCheckDto> checks) {
        return checks.stream().allMatch(c -> c.passed() || !c.blocking());
    }

    /** Runs every check, in a stable order (kind, then account code). */
    public static List<TieOutCheckDto> run(GoLiveData data) {
        List<TieOutCheckDto> out = new ArrayList<>();
        String ccy = data.functionalCurrency();
        Map<String, GoLiveData.ChartAccount> chart = new HashMap<>();
        Map<UUID, GoLiveData.ChartAccount> chartById = new HashMap<>();
        data.chart().forEach(a -> {
            chart.put(a.code(), a);
            chartById.put(a.id(), a);
        });
        Map<String, Long> tb = trialBalanceByAccount(data);

        // 1. TRIAL_BALANCE_BALANCED (per file; one file in R1)
        if (!data.hasTrialBalance()) {
            out.add(check("TRIAL_BALANCE_BALANCED", TieOutKind.TRIAL_BALANCE_BALANCED, true, false, null, null, null,
                    0, 0, ccy, "no OPENING_TB file is published"));
        } else {
            Map<String, long[]> perCurrency = new TreeMap<>();
            for (GoLiveData.TbLine l : data.trialBalance()) {
                long[] dc = perCurrency.computeIfAbsent(l.currency() == null ? ccy : l.currency(), k -> new long[2]);
                if (l.amountMinor() >= 0) {
                    dc[0] = Math.addExact(dc[0], l.amountMinor());
                } else {
                    dc[1] = Math.addExact(dc[1], -l.amountMinor());
                }
            }
            if (perCurrency.isEmpty()) {
                perCurrency.put(ccy, new long[2]);
            }
            perCurrency.forEach((currency, dc) -> out.add(check("TRIAL_BALANCE_BALANCED" + suffix(currency, ccy),
                    TieOutKind.TRIAL_BALANCE_BALANCED, true, dc[0] == dc[1], null, null, null, dc[0], dc[1], currency,
                    dc[0] == dc[1] ? "debits equal credits" : "debits and credits differ")));
        }

        // 2. ACCOUNT_IN_CHART (per account code named by the files)
        Map<String, String> moneyLedgerCodes = new HashMap<>();
        for (GoLiveData.MoneyAccount m : data.moneyAccounts()) {
            GoLiveData.ChartAccount a = chartById.get(m.ledgerAccountId());
            if (a != null) {
                moneyLedgerCodes.put(m.code(), a.code());
            }
        }
        Set<String> codes = new LinkedHashSet<>();
        data.trialBalance().forEach(l -> codes.add(l.accountCode()));
        data.items().forEach(i -> codes.add(i.accountCode()));
        for (String code : new java.util.TreeSet<>(codes)) {
            GoLiveData.ChartAccount a = chart.get(code);
            String problem = null;
            if (a == null) {
                problem = "account " + code + " is not in the chart";
            } else if (!a.postable()) {
                problem = "account " + code + " is a header account";
            } else if (!a.active()) {
                problem = "account " + code + " is inactive";
            } else {
                for (GoLiveData.ItemLine i : data.items()) {
                    if (!i.accountCode().equals(code)) {
                        continue;
                    }
                    if (CONTROL_ITEM_TYPES.contains(i.lineType()) && !a.control()) {
                        problem = i.lineType() + " items need a control account, " + code + " is not one";
                        break;
                    }
                    if ("BANK_BALANCE".equals(i.lineType())) {
                        if (a.control()) {
                            problem = "bank balances cannot go to the control account " + code;
                            break;
                        }
                        String expected = moneyLedgerCodes.get(i.moneyAccountCode());
                        if (data.moneyAccountsAvailable() && expected != null && !expected.equals(code)) {
                            problem = "money account " + i.moneyAccountCode() + " books to " + expected + ", not " + code;
                            break;
                        }
                    }
                }
            }
            out.add(check("ACCOUNT_IN_CHART:" + code, TieOutKind.ACCOUNT_IN_CHART, true, problem == null,
                    a == null ? null : a.id(), code, null, 0, 0, ccy, problem == null ? "in the chart" : problem));
        }

        // 3. CONTROL_ACCOUNT_ITEMS (per control account in the TB or the items)
        Map<String, Long> itemSums = new TreeMap<>();
        for (GoLiveData.ItemLine i : data.items()) {
            GoLiveData.ChartAccount a = chart.get(i.accountCode());
            if (a != null && a.control()) {
                itemSums.merge(i.accountCode(), i.amountMinor(), Math::addExact);
            }
        }
        Set<String> controlCodes = new java.util.TreeSet<>(itemSums.keySet());
        tb.keySet().stream().filter(c -> chart.containsKey(c) && chart.get(c).control()).forEach(controlCodes::add);
        for (String code : controlCodes) {
            long expected = tb.getOrDefault(code, 0L);
            long actual = itemSums.getOrDefault(code, 0L);
            out.add(check("CONTROL_ACCOUNT_ITEMS:" + code, TieOutKind.CONTROL_ACCOUNT_ITEMS, true, expected == actual,
                    chart.get(code).id(), code, null, expected, actual, ccy,
                    expected == actual ? "items equal the trial balance" : "items differ from the trial balance"));
        }

        // 4. MONEY_ACCOUNT_BALANCE
        Map<String, Long> bankItems = new TreeMap<>();
        Map<String, String> bankItemAccount = new HashMap<>();
        for (GoLiveData.ItemLine i : data.items()) {
            if ("BANK_BALANCE".equals(i.lineType()) && i.moneyAccountCode() != null) {
                bankItems.merge(i.moneyAccountCode(), i.amountMinor(), Math::addExact);
                bankItemAccount.putIfAbsent(i.moneyAccountCode(), i.accountCode());
            }
        }
        Set<String> moneyCodes = new java.util.TreeSet<>(bankItems.keySet());
        for (GoLiveData.MoneyAccount m : data.moneyAccounts()) {
            String code = moneyLedgerCodes.get(m.code());
            if (code != null && tb.containsKey(code)) {
                moneyCodes.add(m.code());
            }
        }
        Map<String, GoLiveData.MoneyAccount> money = new HashMap<>();
        data.moneyAccounts().forEach(m -> money.put(m.code(), m));
        for (String maCode : moneyCodes) {
            GoLiveData.MoneyAccount m = money.get(maCode);
            String accountCode = m != null && moneyLedgerCodes.containsKey(maCode) ? moneyLedgerCodes.get(maCode)
                    : bankItemAccount.get(maCode);
            GoLiveData.ChartAccount a = accountCode == null ? null : chart.get(accountCode);
            long expected = accountCode == null ? 0 : tb.getOrDefault(accountCode, 0L);
            Long item = bankItems.get(maCode);
            long actual = item == null ? 0 : item;
            boolean ok = item != null && expected == actual;
            out.add(check("MONEY_ACCOUNT_BALANCE:" + maCode, TieOutKind.MONEY_ACCOUNT_BALANCE, true, ok,
                    a == null ? null : a.id(), accountCode, maCode, expected, actual, ccy,
                    item == null ? "no BANK_BALANCE item for " + maCode
                            : ok ? "the bank balance equals the trial balance" : "the bank balance differs"));
            if (!data.moneyAccountsAvailable()) {
                out.add(check("MONEY_ACCOUNT_STATEMENT:" + maCode, TieOutKind.MONEY_ACCOUNT_BALANCE, false, true,
                        a == null ? null : a.id(), accountCode, maCode, expected, expected, ccy,
                        "source not available"));
            } else if (m == null || m.firstStatementOpeningMinor() == null) {
                out.add(check("MONEY_ACCOUNT_STATEMENT:" + maCode, TieOutKind.MONEY_ACCOUNT_BALANCE, false, true,
                        a == null ? null : a.id(), accountCode, maCode, expected, expected, ccy,
                        "pending: no bank statement after the cut-over yet (banking re-checks it as STATEMENT_GAP)"));
            } else {
                long opening = m.firstStatementOpeningMinor();
                out.add(check("MONEY_ACCOUNT_STATEMENT:" + maCode, TieOutKind.MONEY_ACCOUNT_BALANCE, true,
                        opening == expected, a == null ? null : a.id(), accountCode, maCode, expected, opening, ccy,
                        opening == expected ? "the first statement opens at the trial balance"
                                : "the first statement opens at another balance"));
            }
        }

        // 5. ITEM_KEYS_VALID (per items file; one in R1)
        if (data.hasItems() || !data.items().isEmpty()) {
            List<String> problems = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (GoLiveData.ItemLine i : data.items()) {
                GoLiveData.ChartAccount a = chart.get(i.accountCode());
                if (a == null || !a.control()) {
                    continue;
                }
                if (i.openItemKey() == null || !OpenItemKeys.isValid(i.openItemKey())) {
                    problems.add("invalid key " + i.openItemKey() + " (" + i.lineType() + ")");
                    continue;
                }
                if (!seen.add(i.accountCode() + "|" + i.openItemKey())) {
                    problems.add("key " + i.openItemKey() + " twice on " + i.accountCode());
                }
                if (i.amountMinor() == 0 || Side.of(i.amountMinor()) != Side.valueOf(a.normalSide())) {
                    problems.add("item " + i.openItemKey() + " has amount " + i.amountMinor() + " against "
                            + a.code() + "'s " + a.normalSide() + " side");
                }
            }
            out.add(check("ITEM_KEYS_VALID", TieOutKind.ITEM_KEYS_VALID, true, problems.isEmpty(), null, null, null,
                    0, problems.size(), ccy, problems.isEmpty() ? "every item has a unique, valid key"
                            : String.join("; ", problems.subList(0, Math.min(problems.size(), 20)))));
        }

        // 6. SHIPMENT_KNOWN (non-blocking)
        long pendingCod = data.items().stream().filter(i -> "PENDING_COD".equals(i.lineType())).count();
        if (pendingCod > 0) {
            if (!data.shipmentsAvailable()) {
                out.add(check("SHIPMENT_KNOWN", TieOutKind.SHIPMENT_KNOWN, false, true, null, null, null, pendingCod,
                        pendingCod, ccy, "source not available"));
            } else {
                List<String> unknown = data.unknownAwbs();
                out.add(check("SHIPMENT_KNOWN", TieOutKind.SHIPMENT_KNOWN, false, unknown.isEmpty(), null, null, null,
                        pendingCod, pendingCod - unknown.size(), ccy, unknown.isEmpty()
                                ? "every pending COD parcel is a known shipment"
                                : unknown.size() + " unknown AWBs: "
                                        + String.join(", ", unknown.subList(0, Math.min(20, unknown.size())))));
            }
        }
        return out;
    }

    /**
     * The opening lines (11.4 step 3): per TB account, a control account gives one line per item, any other account
     * one line with its TB amount; zero lines dropped; ordered by account code, then key.
     */
    public static List<GoLiveApproved.Line> freeze(GoLiveData data) {
        Map<String, GoLiveData.ChartAccount> chart = new HashMap<>();
        data.chart().forEach(a -> chart.put(a.code(), a));
        Map<String, Long> tb = trialBalanceByAccount(data);
        Map<String, List<GoLiveData.ItemLine>> itemsByAccount = new TreeMap<>();
        for (GoLiveData.ItemLine i : data.items()) {
            GoLiveData.ChartAccount a = chart.get(i.accountCode());
            if (a != null && a.control()) {
                itemsByAccount.computeIfAbsent(i.accountCode(), k -> new ArrayList<>()).add(i);
            }
        }
        Set<String> codes = new java.util.TreeSet<>(tb.keySet());
        codes.addAll(itemsByAccount.keySet());
        List<GoLiveApproved.Line> lines = new ArrayList<>();
        for (String code : codes) {
            GoLiveData.ChartAccount a = chart.get(code);
            if (a != null && a.control()) {
                List<GoLiveData.ItemLine> items = new ArrayList<>(itemsByAccount.getOrDefault(code, List.of()));
                items.sort(java.util.Comparator.comparing(GoLiveData.ItemLine::openItemKey));
                for (GoLiveData.ItemLine i : items) {
                    if (i.amountMinor() != 0) {
                        lines.add(new GoLiveApproved.Line(code, i.openItemKey(), i.partyId(), i.amountMinor(),
                                i.reference(), i.openedOn()));
                    }
                }
            } else {
                long amount = tb.getOrDefault(code, 0L);
                if (amount != 0) {
                    lines.add(new GoLiveApproved.Line(code, null, null, amount, "Opening balance " + code, null));
                }
            }
        }
        return lines;
    }

    static Map<String, Long> trialBalanceByAccount(GoLiveData data) {
        Map<String, Long> tb = new LinkedHashMap<>();
        for (GoLiveData.TbLine l : data.trialBalance()) {
            tb.merge(l.accountCode(), l.amountMinor(), Math::addExact);
        }
        return tb;
    }

    private static String suffix(String currency, String functional) {
        return currency.equals(functional) ? "" : ":" + currency;
    }

    private static TieOutCheckDto check(String id, TieOutKind kind, boolean blocking, boolean passed, UUID accountId,
            String accountCode, String moneyAccountCode, long expected, long actual, String currency, String message) {
        long difference = kind == TieOutKind.ITEM_KEYS_VALID ? actual
                : kind == TieOutKind.SHIPMENT_KNOWN ? expected - actual : expected - actual;
        return new TieOutCheckDto(id, kind, blocking, passed, accountId, accountCode, moneyAccountCode, expected,
                actual, difference, currency, message);
    }
}
