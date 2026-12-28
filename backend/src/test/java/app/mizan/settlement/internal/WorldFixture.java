package app.mizan.settlement.internal;

import app.mizan.seed.generator.GeneratedWorld;
import app.mizan.seed.generator.GeneratorConfig;
import app.mizan.seed.generator.WorldGenerator;
import app.mizan.settlement.ContractTerms;
import app.mizan.settlement.FeeType;
import app.mizan.settlement.LineRole;
import app.mizan.settlement.internal.Model.CodChange;
import app.mizan.settlement.internal.Model.Line;
import app.mizan.settlement.internal.Model.Shipment;
import app.mizan.settlement.internal.Model.ShipmentLine;
import app.mizan.settlement.internal.Model.Statement;
import app.mizan.settlement.internal.StatementSettler.Pricing;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The generator's default world (docs/spec/generator.md) in settlement's read models: shipments as commerce's
 * {@code v_shipment} shows them, statement lines as intake's canonical lines, and the five seed contracts. Shared by the
 * unit tests and the ITs; generated once.
 */
final class WorldFixture {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final List<String> PROVIDERS = List.of("SWIFT", "NILE", "SHIPHUB", "LOTUS", "CANAL");

    private static GeneratedWorld world;
    private static Map<String, ContractTerms> terms;
    private static Map<String, LocalDate> effectiveFrom;

    private WorldFixture() {
    }

    static synchronized GeneratedWorld world() {
        if (world == null) {
            world = WorldGenerator.generate(GeneratorConfig.defaults());
        }
        return world;
    }

    /** A stable id per name (party code, AWB, statement key, line). */
    static UUID id(String name) {
        return UUID.nameUUIDFromBytes(("settlement-test|" + name).getBytes(StandardCharsets.UTF_8));
    }

    static synchronized Map<String, ContractTerms> terms() {
        if (terms == null) {
            terms = new LinkedHashMap<>();
            effectiveFrom = new LinkedHashMap<>();
            JsonNode index = read("providers.json");
            for (JsonNode provider : index.get("providers")) {
                String code = provider.get("code").asString();
                terms.put(code, JSON.treeToValue(read(provider.get("contractFile").asString()), ContractTerms.class));
                effectiveFrom.put(code, LocalDate.parse(provider.get("effectiveFrom").asString()));
            }
        }
        return terms;
    }

    static String termsJson(String code) {
        return read(code + ".json").toString();
    }

    private static JsonNode read(String name) {
        try (InputStream in = WorldFixture.class.getResourceAsStream("/seed/contracts/" + name)) {
            return JSON.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Version 1 of every seed contract, in force from its file's date. */
    static StatementSettler.Contracts contracts() {
        terms();
        return (party, date) -> {
            for (String code : PROVIDERS) {
                if (id(code).equals(party) && !date.isBefore(effectiveFrom.get(code))) {
                    return new Pricing(id("contract|" + code), party, code, terms.get(code), id("calendar"));
                }
            }
            return null;
        };
    }

    static Map<String, UUID> partyIds() {
        Map<String, UUID> ids = new HashMap<>();
        PROVIDERS.forEach(code -> ids.put(code, id(code)));
        return ids;
    }

    // --- shipments ---------------------------------------------------------------------------------------------------

    static Shipment shipment(GeneratedWorld.Shipment s) {
        String order = s.orderName().startsWith("#") ? s.orderName().substring(1) : s.orderName();
        LocalDate finalOn = s.finalAt() == null ? null : s.finalOn();
        boolean delivered = "DELIVERED".equals(s.status()) || "PARTIALLY_DELIVERED".equals(s.status());
        return new Shipment(id(s.awb()), s.awb(), s.awb(), order, StatementSettler.digits(order), id(s.providerCode()),
                id(s.carrierCode()), s.kind(), s.status(), s.expectedCodMinor(), s.collectedCodMinor(), null,
                s.refusalFeeMinor(), s.returnReason(), s.declaredWeightGrams(), s.zone(), s.governorate(),
                s.pickedUpAt() == null ? null : s.pickedUpAt().toLocalDate(), delivered ? finalOn : null,
                "RETURNED".equals(s.status()) ? finalOn : null, s.referenceOnly(), "EGP");
    }

    static List<CodChange> codChanges(GeneratedWorld.Shipment s) {
        return s.codChanges().stream().map(c -> new CodChange(c.sequence(), c.source(), c.oldMinor(), c.newMinor(),
                c.beforeOutForDelivery())).toList();
    }

    static List<ShipmentLine> shipmentLines(GeneratedWorld.Shipment s) {
        boolean partial = "PARTIALLY_DELIVERED".equals(s.status());
        return s.lines().stream().map(l -> new ShipmentLine("OUT", l.qty(), partial ? l.deliveredQty() : null,
                l.grossMinor(), 0, partial ? l.deliveredGrossMinor() : null)).toList();
    }

    // --- statements --------------------------------------------------------------------------------------------------

    static Statement statement(GeneratedWorld.ProviderStatement st, Long declaredNet) {
        String key = st.statementKey() + "#" + st.revision();
        UUID previous = st.revision() == 1 ? null : id(st.statementKey() + "#" + (st.revision() - 1));
        return new Statement(id(key), id("entity"), id("file|" + key), "REMITTANCE", id(st.providerCode()),
                st.statementRef(), st.statementKey(), st.statementDate(), st.revision(), previous, "PUBLISHED", "EGP",
                declaredNet, st.netMinor(), st.lines().size());
    }

    /** The canonical status intake stores: the kind for exchanges, return pickups and cash collections. */
    static String status(GeneratedWorld.StatementLine l) {
        return "FORWARD".equals(l.kind()) ? l.status() : l.kind();
    }

    /** The order number as intake reads it: the hard Nile layout prints Arabic-Indic digits without SB. */
    static String orderNumber(GeneratedWorld.ProviderStatement st, GeneratedWorld.StatementLine l) {
        if (l.orderRef() == null) {
            return null;
        }
        return "NILE_XLSX_V2".equals(st.layout()) ? StatementSettler.digits(l.orderRef()) : l.orderRef();
    }

    static Map<FeeType, Long> fees(GeneratedWorld.StatementLine l) {
        Map<FeeType, Long> fees = new EnumMap<>(FeeType.class);
        for (GeneratedWorld.Fee fee : l.fees()) {
            if (fee.netMinor() != 0) {
                fees.merge(FeeType.valueOf(fee.type()), fee.netMinor(), Long::sum);
            }
        }
        return fees;
    }

    static List<Line> lines(GeneratedWorld.ProviderStatement st) {
        String key = st.statementKey() + "#" + st.revision();
        List<Line> out = new ArrayList<>();
        for (GeneratedWorld.StatementLine l : st.lines()) {
            String order = orderNumber(st, l);
            out.add(new Line(id(key + "|" + l.lineNo()), l.lineNo(), LineRole.PARCEL, l.awb(), l.awb(), order,
                    StatementSettler.digits(order), l.carrierCode(), l.eventDate(), status(l), l.returnReason(),
                    l.weightGrams(), l.zone(), l.codMinor(), fees(l), l.vatMinor(), l.netMinor(), null, null, null,
                    null));
        }
        return out;
    }
}
