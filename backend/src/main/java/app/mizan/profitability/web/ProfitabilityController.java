package app.mizan.profitability.web;

import app.mizan.platform.entity.EntityContext;
import app.mizan.profitability.internal.MarginQueries;
import app.mizan.profitability.internal.MarginQueries.CubeRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Profitability (r2c 6.2 E3, E4).
 */
@RestController
@Tag(name = "Profitability", description = "Contribution margin per order, SKU, channel and region")
public class ProfitabilityController {

    private final MarginQueries queries;
    private final EntityContext entities;

    ProfitabilityController(MarginQueries queries, EntityContext entities) {
        this.queries = queries;
        this.entities = entities;
    }

    @GetMapping("/api/profitability/margins")
    @PreAuthorize("hasAuthority('profitability:read')")
    @Operation(summary = "Contribution margin cube (GROUP, ROLLUP or CUBE over 1 to 3 dimensions)",
            description = """
                    dims: 1..3 of channel, provider, carrier, sku, region, paymentMethod, paymentClass, outcome, month \
                    (comma-separated or repeated; groupBy is an alias). from/to required, at most 366 days. \
                    400 invalid_dimension, 400 invalid_range.""")
    public MarginReport margins(
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "groupBy", required = false) String groupBy,
            @RequestParam(name = "channel", required = false) String channel,
            @RequestParam(name = "sku", required = false) String sku,
            @RequestParam(name = "dims", required = false) List<String> dims,
            @RequestParam(name = "mode", required = false, defaultValue = "GROUP") String mode,
            @RequestParam(name = "dateBasis", required = false, defaultValue = "ORDER") String dateBasis,
            @RequestParam(name = "provenance", required = false) List<String> provenance,
            @RequestParam(name = "outcome", required = false) List<String> outcome,
            @RequestParam(name = "providerPartyId", required = false) UUID providerPartyId,
            @RequestParam(name = "paymentClass", required = false) String paymentClass) {
        List<String> dimList = split(dims == null || dims.isEmpty() ? (groupBy == null ? List.of() : List.of(groupBy))
                : dims);
        var entity = entities.requireEntity();
        var cube = queries.cube(entity.id(), entity.functionalCurrency(), new CubeRequest(from, to, dateBasis,
                dimList, mode, split(provenance), split(outcome), blank(channel), providerPartyId, blank(sku),
                blank(paymentClass)));
        return new MarginReport(cube.from(), cube.to(), String.join(",", cube.dims()), cube.currency(), cube.rows(),
                cube.totals(), cube.dims(), cube.mode(), cube.dateBasis(), cube.rowCap(), cube.truncated());
    }

    @GetMapping("/api/profitability/orders/{orderKey}")
    @PreAuthorize("hasAuthority('profitability:read')")
    @Operation(summary = "Margin of one order by line and component, with provenance and sources",
            description = "orderKey: ORDER:{uuid} or MKT:{providerCode}:{orderRef}, URL-encoded. 404 order_margin_not_found.")
    public OrderMarginDetail order(
            @PathVariable("orderKey") String orderKey) {
        var d = queries.order(entities.requireEntityId(), orderKey);
        return new OrderMarginDetail(d.orderKey(), d.orderId(), d.orderNumber(), d.channel(), d.outcome(),
                d.currency(), d.contributionMinor(), d.lines(), d.paymentMethod(), d.paymentClass(), d.region(),
                d.orderDate(), d.outcomeDate(), ref(d.provider()), ref(d.carrier()), d.totals(),
                d.provenanceSummary());
    }

    private static OrderMarginDetail.PartyRef ref(Map<String, Object> party) {
        return party == null ? null : new OrderMarginDetail.PartyRef((UUID) party.get("id"), (String) party.get("code"));
    }

    private static List<String> split(List<String> values) {
        if (values == null) {
            return List.of();
        }
        return values.stream().flatMap(v -> Arrays.stream(v.split(","))).map(String::trim).filter(s -> !s.isEmpty())
                .toList();
    }

    private static String blank(String v) {
        return v == null || v.isBlank() ? null : v;
    }
}
