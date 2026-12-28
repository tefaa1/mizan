package app.mizan.commerce.web;

import app.mizan.commerce.MoneyState;
import app.mizan.commerce.ShipmentKind;
import app.mizan.commerce.ShipmentStatus;
import app.mizan.platform.web.CursorPage;
import app.mizan.platform.entity.EntityContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Shipments of the request's legal entity (screen 5) and the money journey of one shipment (screen 6).
 */
@RestController
@Tag(name = CommerceApi.TAG, description = CommerceApi.TAG_DESCRIPTION)
public class ShipmentsController {

    private final CommerceReads reads;
    private final EntityContext entityContext;

    ShipmentsController(CommerceReads reads, EntityContext entityContext) {
        this.reads = reads;
        this.entityContext = entityContext;
    }

    @GetMapping("/api/shipments")
    @PreAuthorize(CommerceApi.READ)
    @Operation(summary = "List shipments, newest first (keyset cursor)",
            description = "Filters: kind, status, moneyState, provider and carrier party, orderId, referenceOnly, "
                    + "pickup date range (from/to inclusive) and q (AWB or order number, matched in normalised form). "
                    + "nextCursor is null on the last page.")
    @Parameter(name = "X-Mizan-Entity", in = ParameterIn.HEADER, description = CommerceApi.ENTITY_HEADER_DESCRIPTION,
            schema = @Schema(type = "string", format = "uuid"))
    public CursorPage<ShipmentSummary> list(
            @RequestParam(name = "cursor", required = false) @Size(max = 512)
            @Pattern(regexp = CommerceApi.CURSOR_PATTERN) String cursor,
            @RequestParam(name = "limit", defaultValue = "50") @Min(1) @Max(200) int limit,
            @RequestParam(name = "kind", required = false) ShipmentKind kind,
            @RequestParam(name = "status", required = false) ShipmentStatus status,
            @RequestParam(name = "moneyState", required = false) MoneyState moneyState,
            @RequestParam(name = "providerPartyId", required = false) UUID providerPartyId,
            @RequestParam(name = "carrierPartyId", required = false) UUID carrierPartyId,
            @RequestParam(name = "orderId", required = false) UUID orderId,
            @RequestParam(name = "referenceOnly", required = false) Boolean referenceOnly,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "q", required = false) @Size(min = 1, max = 64) String q,
            @Parameter(description = "Exact AWB, matched in normalised form (added after the contract phase)")
            @RequestParam(name = "awb", required = false) @Size(min = 1, max = 64) String awb) {
        return reads.shipments(entityContext.requireEntityId(), cursor, limit,
                new CommerceReads.ShipmentFilter(kind, status, moneyState, providerPartyId, carrierPartyId, orderId,
                        referenceOnly, from, to, q, awb));
    }

    @GetMapping("/api/shipments/{id}/money-journey")
    @PreAuthorize(CommerceApi.READ)
    @Operation(summary = "Get the money journey of a shipment",
            description = "Order, lines, COD history, courier timeline, the business event and its journal, the "
                    + "Cash-at-courier open item, remittance lines and exceptions. 404 shipment_not_found when the "
                    + "shipment does not exist in the request's legal entity.")
    @Parameter(name = "X-Mizan-Entity", in = ParameterIn.HEADER, description = CommerceApi.ENTITY_HEADER_DESCRIPTION,
            schema = @Schema(type = "string", format = "uuid"))
    public MoneyJourney moneyJourney(@PathVariable("id") UUID id) {
        return reads.moneyJourney(entityContext.requireEntityId(), id).orElseThrow(CommerceReads::shipmentNotFound);
    }
}
