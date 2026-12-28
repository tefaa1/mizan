package app.mizan.settlement.web;

import app.mizan.settlement.ContractTerms.PayoutCadence;
import app.mizan.settlement.ProviderKind;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A provider of the current entity on the Providers screen (screen 10): the party, its contract in force on the business
 * date, a future-dated version if one is waiting, and its remittance lag ({@code settlement.v_provider_lag}).
 *
 * @param id               provider party id
 * @param kind             kind of the latest contract version; null when the provider has no contract
 * @param currentContract  version in force on the business date; null when none
 * @param nextContract     a version that starts after the business date; null when none
 * @param lag              remittance lag; null when the provider has neither a contract in force nor 30 samples
 * @param carriers         aggregators: party codes of the carriers whose contracts price the lines
 */
public record ProviderSummary(
        UUID id,
        String code,
        String nameEn,
        String nameAr,
        ProviderKind kind,
        ContractSummary currentContract,
        ContractSummary nextContract,
        Lag lag,
        List<String> carriers) {

    /** A contract version in one line. */
    public record ContractSummary(
            UUID contractId,
            int version,
            LocalDate effectiveFrom,
            LocalDate effectiveTo,
            PayoutCadence payoutCadence,
            String currency) {
    }

    /**
     * Remittance lag in business days.
     *
     * @param source      HISTORY (30+ samples in the last 180 days) or CONTRACT (the contract's expected lag)
     * @param thresholdBd overdue threshold: floor(p90 + grace)
     */
    public record Lag(int sampleSize, BigDecimal p50Bd, BigDecimal p90Bd, String source, Integer graceBd,
            Integer thresholdBd) {
    }
}
