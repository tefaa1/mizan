package app.mizan.banking.internal;

import app.mizan.banking.matching.MatchEngine;
import app.mizan.banking.matching.SubsetSum;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Banking settings ({@code app.banking.*}): the review lease, the subset-sum cap (24-30) and the engine budgets
 * (docs/spec/banking.md D9, D14). Defaults apply when the keys are absent.
 */
@Component
public class BankingSettings {

    private final Duration claimLease;
    private final int subsetSumCap;
    private final Duration lineBudget;
    private final Duration chunkBudget;
    private final int chunkSize;

    BankingSettings(@Value("${app.banking.claim-lease:PT15M}") Duration claimLease,
            @Value("${app.banking.subset-sum-cap:26}") int subsetSumCap,
            @Value("${app.banking.line-budget:PT0.15S}") Duration lineBudget,
            @Value("${app.banking.chunk-budget:PT10S}") Duration chunkBudget,
            @Value("${app.banking.chunk-size:200}") int chunkSize) {
        if (subsetSumCap < SubsetSum.MIN_CAP || subsetSumCap > SubsetSum.MAX_CAP) {
            throw new IllegalArgumentException("app.banking.subset-sum-cap must be " + SubsetSum.MIN_CAP + "-"
                    + SubsetSum.MAX_CAP + ", was " + subsetSumCap);
        }
        if (chunkSize < 1 || chunkSize > 1000) {
            throw new IllegalArgumentException("app.banking.chunk-size must be 1-1000, was " + chunkSize);
        }
        this.claimLease = claimLease;
        this.subsetSumCap = subsetSumCap;
        this.lineBudget = lineBudget;
        this.chunkBudget = chunkBudget;
        this.chunkSize = chunkSize;
    }

    public Duration claimLease() {
        return claimLease;
    }

    public int chunkSize() {
        return chunkSize;
    }

    public MatchEngine.Settings engineSettings() {
        return new MatchEngine.Settings(subsetSumCap, lineBudget, chunkBudget);
    }
}
