package app.mizan.commerce.support;

import app.mizan.platform.tenancy.TenantContext;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Output VAT codes by country pack and rate (docs/spec/commerce.md 7.2). The tax module's view {@code tax.v_tax_code}
 * decides when it holds an OUTPUT (or, for the zero rate, EXEMPT) code effective on the date; otherwise the constant R1
 * map {@code commerce/tax-codes.json} does. Found codes are cached per tenant, pack and rate.
 */
@Component
public class TaxCodes {

    private record Pack(int standardRateBp, Map<Integer, String> codes) {
    }

    private record CacheKey(Object tenantId, String pack, int rateBp) {
    }

    private final JdbcClient jdbc;
    private final Map<String, Pack> packs;
    private final Map<CacheKey, String> found = new ConcurrentHashMap<>();

    public TaxCodes(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.packs = load(json);
    }

    /** The output VAT code of {@code rateBp} in the pack on {@code on}; empty when neither source maps the rate. */
    public Optional<String> codeFor(String countryPack, int rateBp, LocalDate on) {
        CacheKey key = new CacheKey(TenantContext.current().orElse(null), countryPack, rateBp);
        String cached = found.get(key);
        if (cached != null) {
            return Optional.of(cached);
        }
        Optional<String> code = fromView(countryPack, rateBp, on).or(() -> fromMap(countryPack, rateBp));
        code.ifPresent(c -> found.put(key, c));
        return code;
    }

    /** {@link #codeFor} or {@link CommerceRejected} {@code unmapped_tax_rate}. */
    public String requireCode(String countryPack, int rateBp, LocalDate on) {
        return codeFor(countryPack, rateBp, on).orElseThrow(() -> new CommerceRejected("unmapped_tax_rate",
                "no " + countryPack + " output VAT code for the rate " + rateBp + " bp"));
    }

    /** The standard VAT rate of the pack in basis points (refusal fees, replacements without an order line). */
    public int standardRateBp(String countryPack) {
        Pack pack = packs.get(countryPack);
        if (pack == null) {
            throw new CommerceRejected("unmapped_tax_rate", "no tax codes for the country pack " + countryPack);
        }
        return pack.standardRateBp();
    }

    /** The code of the pack's standard rate. */
    public String standardCode(String countryPack, LocalDate on) {
        return requireCode(countryPack, standardRateBp(countryPack), on);
    }

    private Optional<String> fromView(String countryPack, int rateBp, LocalDate on) {
        if (TenantContext.current().isEmpty()) {
            return Optional.empty();
        }
        return jdbc.sql("""
                        select t.code
                        from tax.v_tax_code t
                        where t.country_pack = :pack
                          and t.rate_bp = :rate
                          and t.kind in ('OUTPUT', 'EXEMPT')
                          and t.effective_from <= :on
                          and (t.effective_to is null or t.effective_to >= :on)
                        order by case t.kind when 'OUTPUT' then 0 else 1 end, t.effective_from desc, t.code
                        limit 1
                        """)
                .param("pack", countryPack)
                .param("rate", rateBp)
                .param("on", on)
                .query(String.class)
                .optional();
    }

    private Optional<String> fromMap(String countryPack, int rateBp) {
        Pack pack = packs.get(countryPack);
        return pack == null ? Optional.empty() : Optional.ofNullable(pack.codes().get(rateBp));
    }

    private static Map<String, Pack> load(JsonMapper json) {
        try (InputStream in = new ClassPathResource("commerce/tax-codes.json").getInputStream()) {
            JsonNode root = json.readTree(in);
            Map<String, Pack> packs = new HashMap<>();
            for (Map.Entry<String, JsonNode> entry : root.properties()) {
                if (entry.getKey().startsWith("_")) {
                    continue;
                }
                Map<Integer, String> codes = new HashMap<>();
                for (Map.Entry<String, JsonNode> code : entry.getValue().path("codes").properties()) {
                    codes.put(Integer.parseInt(code.getKey()), code.getValue().asString());
                }
                packs.put(entry.getKey(), new Pack(entry.getValue().path("standardRateBp").asInt(), Map.copyOf(codes)));
            }
            return Map.copyOf(packs);
        } catch (IOException e) {
            throw new UncheckedIOException("commerce/tax-codes.json is missing", e);
        }
    }
}
