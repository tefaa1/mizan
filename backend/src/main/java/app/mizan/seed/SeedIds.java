package app.mizan.seed;

import java.time.LocalDate;
import java.util.UUID;

/** The fixed ids and dates of the SEED tenant (V2, V5, V7; SPEC 6.1). */
public final class SeedIds {

    /** The SEED tenant (V2). */
    public static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    /** The SEED tenant of the {@code month-end} scenario, built from {@link #TENANT} (r2b 9.1). */
    public static final UUID MONTH_END_TENANT = UUID.fromString("00000000-0000-0000-0000-000000000002");
    /** Entity EG01 "Sahra Botanicals Egypt (fictional)" (V5). */
    public static final UUID EG01 = UUID.fromString("00000000-0000-0000-0004-000000000001");
    /** The store connector SAHRA-STORE ({@code SHOPIFY_MOCK}, V7). */
    public static final String STORE_CONNECTOR = "SAHRA-STORE";
    /** The courier status feed COURIER-FEED ({@code COURIER_FEED_MOCK}, V7). */
    public static final String COURIER_CONNECTOR = "COURIER-FEED";
    /** Cut-over date of EG01. */
    public static final LocalDate CUT_OVER = LocalDate.of(2026, 11, 1);
    /** The seed's business date (V2). */
    public static final LocalDate BUSINESS_DATE = LocalDate.of(2026, 12, 2);

    /** Entity SA01 "Sahra Botanicals KSA (fictional)" (V169) and its cut-over. */
    public static final UUID SA01 = UUID.fromString("00000000-0000-0000-0004-000000000002");
    public static final LocalDate SA01_CUT_OVER = LocalDate.of(2026, 9, 1);
    /** The Salla-shaped store connector of SA01 ({@code SALLA_MOCK}, V169). */
    public static final String SALLA_CONNECTOR = "SAHRA-SALLA";

    private SeedIds() {
    }
}
