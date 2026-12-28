package app.mizan.banking.matching;

import app.mizan.banking.MatchStrategyKind;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * R2a strategy 0, "payment reference" (r2a 11): a line token {@code RUN-[A-Z0-9]+-\d{4}-\d{6}} selects every open
 * {@code PAY:{token}:*} item of the run; they are proposed together when their sum equals the line amount (one bulk
 * debit of a released run). Stored as EXACT_REFERENCE with {@code paymentRun} in the evidence.
 */
public final class PaymentRunReference implements MatchStrategy {

    static final Pattern RUN = Pattern.compile("RUN-[A-Z0-9]+-\\d{4}-\\d{6}");

    @Override
    public MatchStrategyKind kind() {
        return MatchStrategyKind.EXACT_REFERENCE;
    }

    @Override
    public Outcome solve(LineView line, CandidatePool pool, Budget budget) {
        Set<String> runs = new java.util.LinkedHashSet<>();
        for (String text : new String[] {line.reference(), line.narration()}) {
            if (text != null) {
                Matcher m = RUN.matcher(text);
                while (m.find()) {
                    runs.add(m.group());
                }
            }
        }
        List<Solution> solutions = new ArrayList<>();
        for (String run : runs) {
            String prefix = "PAY:" + run + ":";
            List<Solution.Allocation> allocations = new ArrayList<>();
            long sum = 0;
            for (CandidateItem item : pool.openItems()) {
                long available = pool.available(item);
                if (item.itemKey().startsWith(prefix) && Singles.sameSign(line, available)) {
                    allocations.add(new Solution.Allocation(item, available));
                    sum += available;
                }
            }
            if (!allocations.isEmpty() && sum == line.amountMinor()) {
                Map<String, Object> evidence = new LinkedHashMap<>();
                evidence.put("paymentRun", run);
                evidence.put("payments", allocations.size());
                solutions.add(new Solution(List.of(line), allocations, 0, Set.of(), evidence));
            }
        }
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("runTokens", List.copyOf(runs));
        return new Outcome(kind(), solutions, true, evidence);
    }
}
