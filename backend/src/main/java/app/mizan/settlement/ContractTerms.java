package app.mizan.settlement;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.List;
import java.util.Map;

/**
 * The terms of a provider contract version: SPEC 5.5a, also the shape of the seed files {@code seed/contracts/*.json}.
 * JSON member names are the component names. Amounts are minor units of {@link #currency()}, rates are basis points
 * (1400 = 14%), day counts are business days of the contract's calendar. Treat instances as immutable.
 *
 * <p>Storage: the {@link #rateCard()} rows become {@code settlement.rate_card_line} rows and the stored
 * {@code provider_contract.terms} object omits {@code rateCard}; readers add the rows back with
 * {@link #withRateCard(List)}. The database re-checks the stored shape ({@code settlement.contract_terms_valid}).
 *
 * <p>Cross-member rules the service checks (422 {@code contract_invalid}): every rate card zone is a key of
 * {@link #zones()}; a COURIER contract has at least one DELIVERY row per zone; an AGGREGATOR contract has
 * {@link #carriers()} and {@link #aggregatorFeeMinor()} and may have an empty rate card.
 *
 * @param currency           ISO 4217 code of every amount
 * @param zones              zone code -> governorates (destination province names) of the zone
 * @param rateCard           zone x weight band x service x fee type -> amount (net of VAT)
 * @param extraKgMinor       above the largest band: charge per started kilogram on top of the largest band's amount
 * @param codFee             COD collection fee on the collected COD
 * @param returnFeeMinor     return-to-origin fee per parcel
 * @param refusalFee         refusal fees (merchant side charged by the provider, customer side collected as COD)
 * @param aggregatorFeeMinor aggregators only: the aggregator's own fee per parcel (fee type OTHER)
 * @param carriers           aggregators only: party codes of the carriers whose contracts price the lines
 * @param vatRateBp          VAT on every fee
 * @param rounding           rounding of percentage fees and VAT
 * @param tolerance          variances up to max(minor, expected x bp / 10000) are not flagged
 * @param payout             payout cadence and minimum payout
 * @param lag                expected delivery-to-remittance lag and grace (overdue = lag + grace)
 * @param claimWindowsBd     exception type -> claim window in business days from the trigger date
 * @param liability          exception type (or {@value #DEFAULT_LIABILITY}) -> liability rule
 * @param responseTimeBd     business days the provider has to answer a claim
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ContractTerms(
        @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
        @NotEmpty Map<@NotNull @Pattern(regexp = CODE) String, @NotEmpty List<@NotBlank String>> zones,
        @NotNull List<@NotNull @Valid RateCardRow> rateCard,
        @NotNull @PositiveOrZero Long extraKgMinor,
        @NotNull @Valid CodFee codFee,
        @NotNull @PositiveOrZero Long returnFeeMinor,
        @NotNull @Valid RefusalFee refusalFee,
        @PositiveOrZero Long aggregatorFeeMinor,
        List<@NotNull @Pattern(regexp = CODE) String> carriers,
        @JsonAlias("vatBp") @NotNull @Min(0) @Max(10_000) Integer vatRateBp,
        @NotNull @Valid Rounding rounding,
        @NotNull @Valid Tolerance tolerance,
        @NotNull @Valid Payout payout,
        @NotNull @Valid Lag lag,
        @NotNull Map<@NotNull @Pattern(regexp = CODE) String, @NotNull @Min(0) @Max(3650) Integer> claimWindowsBd,
        @NotNull Map<@NotNull @Pattern(regexp = CODE) String, @NotNull @Valid LiabilityRule> liability,
        @NotNull @Min(0) @Max(365) Integer responseTimeBd,
        @JsonAnySetter @JsonAnyGetter Map<String, Object> extensions) {

    /**
     * R1 shape. R2 kinds (OWN_RIDERS, PLATFORM_WALLET, GATEWAY, MARKETPLACE) keep their kind-specific members
     * ({@code settleToMoneyAccountCode}, {@code labelRates}, {@code captureFee}, {@code referralBp}, {@code reserve},
     * ...; r2a 2.8, r2c 3.5) in {@code extensions}, written back flat into the stored terms.
     */
    public ContractTerms(String currency, Map<String, List<String>> zones, List<RateCardRow> rateCard,
            Long extraKgMinor, CodFee codFee, Long returnFeeMinor, RefusalFee refusalFee, Long aggregatorFeeMinor,
            List<String> carriers, Integer vatRateBp, Rounding rounding, Tolerance tolerance, Payout payout, Lag lag,
            Map<String, Integer> claimWindowsBd, Map<String, LiabilityRule> liability, Integer responseTimeBd) {
        this(currency, zones, rateCard, extraKgMinor, codFee, returnFeeMinor, refusalFee, aggregatorFeeMinor, carriers,
                vatRateBp, rounding, tolerance, payout, lag, claimWindowsBd, liability, responseTimeBd, null);
    }

    /** A kind-specific member of the R2 kinds, or null. */
    @JsonIgnore
    public Object extension(String name) {
        return extensions == null ? null : extensions.get(name);
    }

    /** Zone, service, carrier and exception type codes: upper case letters, digits and underscores. */
    public static final String CODE = "[A-Z][A-Z0-9_]*";

    /** The liability key that applies to exception types without a rule of their own. */
    public static final String DEFAULT_LIABILITY = "DEFAULT";

    /** Bean Validation: the liability map has a {@value #DEFAULT_LIABILITY} rule. */
    @JsonIgnore
    @AssertTrue(message = "liability must contain a DEFAULT rule")
    public boolean isLiabilityDefaulted() {
        return liability == null || liability.containsKey(DEFAULT_LIABILITY);
    }

    /** The same terms with {@code rows} as the rate card (the stored terms carry none). */
    public ContractTerms withRateCard(List<RateCardRow> rows) {
        return new ContractTerms(currency, zones, rows, extraKgMinor, codFee, returnFeeMinor, refusalFee,
                aggregatorFeeMinor, carriers, vatRateBp, rounding, tolerance, payout, lag, claimWindowsBd, liability,
                responseTimeBd, extensions);
    }

    /**
     * One rate card row. A weight band is (the previous row's maxGrams for the same zone, service and fee type,
     * {@code maxGrams}]; the price of weight w is the first row with {@code maxGrams >= w}.
     */
    public record RateCardRow(
            @NotNull @Pattern(regexp = CODE) String zone,
            @NotNull @Positive Integer maxGrams,
            @NotNull @Pattern(regexp = CODE) String service,
            @NotNull FeeType feeType,
            @NotNull @PositiveOrZero Long amountMinor) {
    }

    /** COD fee = round(collected COD x rateBp / 10000), clamped to [minMinor, maxMinor]; 0 when the COD is <= 0. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CodFee(
            @NotNull @Min(0) @Max(10_000) Integer rateBp,
            @NotNull @PositiveOrZero Long minMinor,
            @NotNull @PositiveOrZero Long maxMinor,
            @PositiveOrZero Long flatMinor) {

        /** R1 shape (no flat fee). */
        public CodFee(Integer rateBp, Long minMinor, Long maxMinor) {
            this(rateBp, minMinor, maxMinor, null);
        }

        /** Bean Validation: the clamp range is ordered. */
        @JsonIgnore
        @AssertTrue(message = "codFee.minMinor must not exceed codFee.maxMinor")
        public boolean isRangeOrdered() {
            return minMinor == null || maxMinor == null || minMinor <= maxMinor;
        }
    }

    /**
     * Refusal fees: {@code merchantMinor} is charged to the merchant (fee type REFUSAL); {@code customerMinor} is what
     * the provider may collect from a refusing customer, which then arrives as that parcel's COD.
     */
    public record RefusalFee(
            @NotNull @PositiveOrZero Long merchantMinor,
            @NotNull @PositiveOrZero Long customerMinor) {
    }

    /** Rounding of percentage fees and VAT. */
    public record Rounding(@NotNull RoundingMode mode, @NotNull RoundingLevel level) {
    }

    /** Allowed variance: max({@code minor}, round(expected x {@code bp} / 10000)). */
    public record Tolerance(
            @NotNull @PositiveOrZero Long minor,
            @NotNull @Min(0) @Max(10_000) Integer bp) {
    }

    /** Payout cadence and the minimum balance the provider pays out. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Payout(@NotNull PayoutCadence cadence, @NotNull @PositiveOrZero Long minimumMinor,
            String cycle, List<String> days, String cycleEndDay, String payoutDay, Integer statementOffsetDays,
            Integer payoutOffsetDays, String remitsTo) {

        /** R1 shape (R2c schedule members null). */
        public Payout(PayoutCadence cadence, Long minimumMinor) {
            this(cadence, minimumMinor, null, null, null, null, null, null, null);
        }
    }

    /** Expected delivery-to-remittance lag and grace, in business days. */
    public record Lag(
            @NotNull @Min(0) @Max(365) Integer expectedBd,
            @NotNull @Min(0) @Max(365) Integer graceBd) {
    }

    /**
     * How much of an exception's exposure the provider is liable for. DECLARED_VALUE_CAPPED needs {@code capMinor};
     * FLAT_CAP_BY_WEIGHT needs {@code weightCaps}; VALUE_PLUS_SHIPPING may have {@code capMinor}.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LiabilityRule(
            @NotNull LiabilityRuleKind rule,
            @PositiveOrZero Long capMinor,
            List<@NotNull @Valid WeightCap> weightCaps) {

        /** Bean Validation: the members the rule needs are present. */
        @JsonIgnore
        @AssertTrue(message = "liability rule lacks capMinor or weightCaps")
        public boolean isComplete() {
            if (rule == null) {
                return true;
            }
            return switch (rule) {
                case DECLARED_VALUE_CAPPED -> capMinor != null;
                case FLAT_CAP_BY_WEIGHT -> weightCaps != null && !weightCaps.isEmpty();
                case FULL_EXPOSURE, VALUE_PLUS_SHIPPING -> true;
            };
        }
    }

    /** FLAT_CAP_BY_WEIGHT: the cap for parcels up to {@code maxGrams} (first row with maxGrams >= weight). */
    public record WeightCap(@NotNull @Positive Integer maxGrams, @NotNull @PositiveOrZero Long capMinor) {
    }

    /** Rounding modes of percentage fees and VAT. */
    public enum RoundingMode {
        HALF_UP, HALF_EVEN, DOWN, UP;

        /** The {@link java.math.RoundingMode} with the same meaning. */
        public java.math.RoundingMode toJava() {
            return switch (this) {
                case HALF_UP -> java.math.RoundingMode.HALF_UP;
                case HALF_EVEN -> java.math.RoundingMode.HALF_EVEN;
                case DOWN -> java.math.RoundingMode.DOWN;
                case UP -> java.math.RoundingMode.UP;
            };
        }
    }

    /** LINE: round each fee's VAT per line. STATEMENT: round once on the statement total (R2; R1 audits LINE). */
    public enum RoundingLevel {
        LINE, STATEMENT
    }

    /** How often the provider pays out; VIA_AGGREGATOR = paid through an aggregator's statements. */
    public enum PayoutCadence {
        DAILY, TWICE_WEEKLY, WEEKLY, BIWEEKLY, MONTHLY, VIA_AGGREGATOR
    }

    /** Liability rules (PRODUCT 4.3). FULL_EXPOSURE is the default when a contract names nothing else. */
    public enum LiabilityRuleKind {
        FULL_EXPOSURE, DECLARED_VALUE_CAPPED, FLAT_CAP_BY_WEIGHT, VALUE_PLUS_SHIPPING
    }
}
