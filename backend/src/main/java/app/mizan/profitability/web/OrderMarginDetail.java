package app.mizan.profitability.web;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * E4 answer, r2c 6.2 {@code OrderMarginDto} (contract DTO with PRF's added members). {@code totalMarginMinor} = the
 * contribution. Each line: {@code lineKey, sku, qty, deliveredQty, contributionMinor, components[{component,
 * provenance, amountMinor, sources[{type, ref, amountMinor}]}]}. {@code totals}: {@code <component>Minor},
 * {@code contributionMinor}, {@code marginBp}; {@code provenanceSummary}: {@code actualMinor, estimatedMinor,
 * allocatedMinor} (absolute amounts).
 */
public record OrderMarginDetail(
        String orderKey,
        UUID orderId,
        String orderNumber,
        String channel,
        String outcome,
        String currency,
        long totalMarginMinor,
        List<Map<String, Object>> lines,
        String paymentMethod,
        String paymentClass,
        String region,
        LocalDate orderDate,
        LocalDate outcomeDate,
        PartyRef provider,
        PartyRef carrier,
        Map<String, Object> totals,
        Map<String, Object> provenanceSummary) {

    /** A provider or carrier. */
    public record PartyRef(UUID id, String code) {
    }
}
