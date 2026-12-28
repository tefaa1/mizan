package app.mizan.commerce.web;

import app.mizan.commerce.OrderStatus;
import app.mizan.commerce.PaymentMethod;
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

/** Orders of the request's legal entity (screen 5). */
@RestController
@Tag(name = CommerceApi.TAG, description = CommerceApi.TAG_DESCRIPTION)
public class OrdersController {

    private final CommerceReads reads;
    private final EntityContext entityContext;

    OrdersController(CommerceReads reads, EntityContext entityContext) {
        this.reads = reads;
        this.entityContext = entityContext;
    }

    @GetMapping("/api/orders")
    @PreAuthorize(CommerceApi.READ)
    @Operation(summary = "List orders, newest order time first (keyset cursor)",
            description = "Filters: status, paymentMethod, channel (SHOPIFY, SALLA), referenceOnly, order date range (from/to inclusive, entity "
                    + "time zone) and q (order number, store order id or AWB, matched in normalised form). "
                    + "nextCursor is null on the last page.")
    @Parameter(name = "X-Mizan-Entity", in = ParameterIn.HEADER, description = CommerceApi.ENTITY_HEADER_DESCRIPTION,
            schema = @Schema(type = "string", format = "uuid"))
    public CursorPage<OrderSummary> list(
            @RequestParam(name = "cursor", required = false) @Size(max = 512)
            @Pattern(regexp = CommerceApi.CURSOR_PATTERN) String cursor,
            @RequestParam(name = "limit", defaultValue = "50") @Min(1) @Max(200) int limit,
            @RequestParam(name = "status", required = false) OrderStatus status,
            @RequestParam(name = "paymentMethod", required = false) PaymentMethod paymentMethod,
            @RequestParam(name = "channel", required = false) @Pattern(regexp = "^[A-Z]{2,20}$") String channel,
            @RequestParam(name = "referenceOnly", required = false) Boolean referenceOnly,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "q", required = false) @Size(min = 1, max = 64) String q) {
        return reads.orders(entityContext.requireEntityId(), cursor, limit,
                new CommerceReads.OrderFilter(status, paymentMethod, channel, referenceOnly, from, to, q));
    }

    @GetMapping("/api/orders/{id}")
    @PreAuthorize(CommerceApi.READ)
    @Operation(summary = "Get an order with its lines and shipments",
            description = "404 order_not_found when the order does not exist in the request's legal entity.")
    @Parameter(name = "X-Mizan-Entity", in = ParameterIn.HEADER, description = CommerceApi.ENTITY_HEADER_DESCRIPTION,
            schema = @Schema(type = "string", format = "uuid"))
    public OrderDetail get(@PathVariable("id") UUID id) {
        return reads.order(entityContext.requireEntityId(), id).orElseThrow(CommerceReads::orderNotFound);
    }
}
