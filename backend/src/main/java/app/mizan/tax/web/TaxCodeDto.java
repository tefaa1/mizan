package app.mizan.tax.web;

import app.mizan.tax.TaxCodeKind;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One effective-dated tax code. {@code rateBp}: basis points (1400 = 14.00 %); {@code source}: the legal source;
 * {@code lastVerified}: when a person last checked it; {@code verifyNote}: the caveat shown next to the rate.
 */
public record TaxCodeDto(
        UUID id,
        String countryPack,
        String code,
        String nameEn,
        String nameAr,
        int rateBp,
        TaxCodeKind kind,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        String source,
        LocalDate lastVerified,
        String verifyNote) {
}
