package app.mizan.tax;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * A received e-invoice in one shape for ETA and UBL (r2c 3.4): the payload of tax.e_invoice_document.
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record ReceivedDocument(
        String sourceFormat,
        String internalId,
        String externalUuid,
        LocalDate issuedOn,
        String issueTime,
        String typeCode,
        String invoiceSubtype,
        Party seller,
        Party buyer,
        String currency,
        long netMinor,
        long vatMinor,
        long totalMinor,
        String consignmentRef,
        List<Line> lines) {

    /** Seller or buyer. */
    public record Party(
            String name,
            String vatNumber,
            String crNumber,
            String city,
            String countryCode) {
    }

    /** One line. */
    public record Line(
            int lineNo,
            String description,
            String itemCode,
            String sku,
            BigDecimal quantity,
            String unitType,
            long unitPriceMinor,
            long discountMinor,
            long netMinor,
            String taxCategory,
            String taxCode,
            int vatRateBp,
            long vatMinor,
            String costComponent) {
    }
}
