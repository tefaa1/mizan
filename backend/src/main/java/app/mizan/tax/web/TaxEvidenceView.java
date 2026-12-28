package app.mizan.tax.web;

import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * The tax evidence views (r2b 6.3 T5): {@code feeInvoices} = {@code FeeInvoiceTieout} rows ({@code providerPartyId,
 * providerCode, providerName, keyMonth, feeinvKey, statementsNetMinor, statementsVatMinor, pendingVatMinor,
 * pendingSince, ageBd, document{id, internalId, issuedOn, netMinor, vatMinor}, differenceNetMinor,
 * differenceVatMinor, toleranceMinor, status, exceptionId}); {@code coverage} = {@code OutputCoverage}
 * ({@code periodId, periodCode, countryPack, findings[], counts{total, unresolved, byType}, comparison{...},
 * sources{...}}) and {@code findings} its findings.
 *
 * <p>Contract record of the R2 contracts phase: {@code coverage} was added by lane TAX.
 */
public record TaxEvidenceView(
        String view,
        String keyMonth,
        UUID periodId,
        List<JsonNode> feeInvoices,
        List<JsonNode> findings,
        JsonNode coverage) {
}
