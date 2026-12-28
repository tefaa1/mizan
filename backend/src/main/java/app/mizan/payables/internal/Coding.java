package app.mizan.payables.internal;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Accounts, tax codes and the remembered-coding suggestions of bill lines (r2a 2.4, 4.1). */
@Component
class Coding {

    /** Fallback rates when {@code tax.v_tax_code} has no row for a code (WHT codes arrive with the TAX lane). */
    private static final Map<String, Integer> FALLBACK_BP = Map.of("EG-VAT-14", 1400, "EG-VAT-10-PRO", 1000,
            "EG-EXEMPT", 0, "EG-OUT-OF-SCOPE", 0, "EG-RC-14", 1400, "SA-VAT-15", 1500, "SA-RC-15", 1500,
            "SA-EXEMPT", 0, "SA-OUT-OF-SCOPE", 0);
    private static final Pattern WHT = Pattern.compile("WHT-(\\d+)$");
    private static final Pattern DIGITS = Pattern.compile("\\d+");

    record Account(UUID id, String code, String systemKey) {
    }

    record Suggestion(UUID accountId, String source) {
    }

    private final PaySupport s;

    Coding(PaySupport s) {
        this.s = s;
    }

    Optional<Account> account(UUID entityId, String codeOrKey) {
        if (codeOrKey == null || codeOrKey.isBlank()) {
            return Optional.empty();
        }
        return s.jdbc.sql("""
                        select id, code, system_key from ledger.v_account
                        where entity_id = :e and (code = :k or system_key = :k) and is_postable
                        order by (code = :k) desc limit 1
                        """)
                .param("e", entityId).param("k", codeOrKey)
                .query((rs, n) -> new Account(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)))
                .optional();
    }

    Optional<Account> account(UUID entityId, UUID accountId) {
        if (accountId == null) {
            return Optional.empty();
        }
        return s.jdbc.sql("select id, code, system_key from ledger.v_account where entity_id = :e and id = :id")
                .param("e", entityId).param("id", accountId)
                .query((rs, n) -> new Account(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)))
                .optional();
    }

    int rateBp(String taxCode, java.time.LocalDate on) {
        Optional<Integer> rate = s.jdbc.sql("""
                        select rate_bp from tax.v_tax_code where code = :c and effective_from <= :d
                          and (effective_to is null or effective_to >= :d) order by effective_from desc limit 1
                        """)
                .param("c", taxCode).param("d", on).query(Integer.class).optional();
        if (rate.isPresent()) {
            return rate.get();
        }
        Integer fallback = FALLBACK_BP.get(taxCode);
        if (fallback != null) {
            return fallback;
        }
        throw PaySupport.unprocessable("unknown_tax_code", "Unknown tax code " + taxCode + ".",
                Map.of("taxCode", String.valueOf(taxCode)));
    }

    static boolean isReverseCharge(String taxCode) {
        return taxCode != null && taxCode.contains("-RC-");
    }

    static boolean isNoVat(String taxCode) {
        return taxCode != null && (taxCode.endsWith("EXEMPT") || taxCode.endsWith("OUT-OF-SCOPE"));
    }

    /** Withholding rate of an {@code EG-WHT-n} code, in basis points (n %). */
    int whtBp(String whtTaxCode, java.time.LocalDate on) {
        if (whtTaxCode == null) {
            return 0;
        }
        Optional<Integer> rate = s.jdbc.sql("select rate_bp from tax.v_tax_code where code = :c limit 1")
                .param("c", whtTaxCode).query(Integer.class).optional();
        if (rate.isPresent()) {
            return rate.get();
        }
        Matcher m = WHT.matcher(whtTaxCode);
        return m.find() ? Integer.parseInt(m.group(1)) * 100 : 0;
    }

    /**
     * The suggested account of a line: the account this party's last coded line used (REMEMBERED), else the vendor's
     * default account (VENDOR_DEFAULT), else the entity's category account (CATEGORY_DEFAULT).
     */
    Optional<Suggestion> suggest(UUID entityId, UUID partyId, String vendorDefault, String category,
            String expenseCategory) {
        if (partyId != null) {
            Optional<UUID> remembered = s.jdbc.sql("""
                            select l.account_id from payables.bill_line l join payables.bill b on b.id = l.bill_id
                            where b.entity_id = :e and b.party_id = :p and l.account_id is not null
                              and b.state not in ('DRAFT', 'VOIDED', 'REJECTED')
                              and (cast(:ec as text) is null or l.expense_category = :ec)
                            order by b.bill_date desc, b.created_at desc, l.line_no limit 1
                            """)
                    .param("e", entityId).param("p", partyId).param("ec", expenseCategory)
                    .query(UUID.class).optional();
            if (remembered.isPresent()) {
                return Optional.of(new Suggestion(remembered.get(), "REMEMBERED"));
            }
        }
        Optional<Account> vendor = account(entityId, vendorDefault);
        if (vendor.isPresent()) {
            return Optional.of(new Suggestion(vendor.get().id(), "VENDOR_DEFAULT"));
        }
        String cat = expenseCategory != null ? expenseCategory : category;
        String key = s.entitySection(entityId, "payables").path("categoryAccounts").path(cat).asString(null);
        return account(entityId, key).map(a -> new Suggestion(a.id(), "CATEGORY_DEFAULT"));
    }

    /** Upper case; spaces, {@code - / _} removed; leading zeros of each digit run removed (r2a 2.4). */
    static String normalize(String number) {
        if (number == null || number.isBlank()) {
            return null;
        }
        String compact = number.toUpperCase(Locale.ROOT).replaceAll("[\\s\\-/_]", "");
        Matcher m = DIGITS.matcher(compact);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String run = m.group().replaceFirst("^0+(?=\\d)", "");
            m.appendReplacement(out, run);
        }
        m.appendTail(out);
        return out.toString();
    }
}
