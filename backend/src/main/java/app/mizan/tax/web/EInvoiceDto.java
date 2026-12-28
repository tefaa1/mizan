package app.mizan.tax.web;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record EInvoiceDto(
        UUID id,
        String direction,
        String countryPack,
        String source,
        String sourceFormat,
        String externalUuid,
        String internalId,
        String documentType,
        String status,
        String evidenceStatus,
        String issuerTaxId,
        String issuerName,
        String receiverTaxId,
        UUID counterpartyPartyId,
        LocalDate issuedOn,
        String currency,
        long netMinor,
        long vatMinor,
        long totalMinor,
        UUID billId,
        String consignmentRef,
        JsonNode checks,
        JsonNode lines,
        UUID rawDocumentId,
        OffsetDateTime createdAt,
        String receiverName,
        String orderReference,
        String typeCode,
        String invoiceSubtype,
        JsonNode qrFields,
        JsonNode referencedUuids,
        OffsetDateTime statusCheckedAt) {
}
