package app.mizan.tax;

/** Installs tax codes (seed builder; R2 country packs). Implemented in the build phase. */
public interface TaxSetup {

    /**
     * Installs the tenant's tax codes of a country pack from {@code tax/<pack>-tax-codes.json} ({@code EG}).
     * Idempotent per (code, effective_from); audited as {@code tax.codes_installed}.
     */
    void installCountryPack(String countryPack);
}
