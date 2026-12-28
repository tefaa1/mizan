package app.mizan.platform.webhooks;

import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A minimal Shopify-shaped store for demos (profile {@code mocks}): sends signed deliveries to one of the caller's
 * connectors exactly like the provider would, through the same intake as {@code POST /api/webhooks/{connectorId}}.
 * Needs a session with {@code admin:connectors} and the CSRF header; it acts in the caller's tenant only.
 */
@RestController
@Profile("mocks")
@Hidden
class ShopifyMockController {

    /**
     * A delivery to send.
     *
     * @param topic   the provider topic, default {@code orders/create}
     * @param eventId the provider event id; default a fresh one (send the same id twice to see deduplication)
     * @param payload the body; default a sample COD order for {@code orders/create}
     */
    record MockEvent(@Size(max = 100) String topic, @Size(max = 200) String eventId, JsonNode payload) {
    }

    private final Connectors connectors;
    private final WebhookIntakeService intake;
    private final JsonMapper json;
    private final AppClock clock;

    ShopifyMockController(Connectors connectors, WebhookIntakeService intake, JsonMapper json, AppClock clock) {
        this.connectors = connectors;
        this.intake = intake;
        this.json = json;
        this.clock = clock;
    }

    @PostMapping("/mock/shopify/connectors/{connectorId}/events")
    @PreAuthorize("hasAuthority('admin:connectors')")
    public ResponseEntity<WebhooksController.DeliveryReceipt> send(@PathVariable("connectorId") UUID connectorId,
            @RequestBody(required = false) MockEvent event) {
        TenantContext.require();
        ConnectorView connector = connectors.find(connectorId)
                .orElseThrow(() -> DomainException.notFound("Connector", connectorId));
        String topic = event == null || event.topic() == null || event.topic().isBlank() ? "orders/create"
                : event.topic().strip();
        String eventId = event == null || event.eventId() == null || event.eventId().isBlank()
                ? "mock-" + Ids.newId() : event.eventId().strip();
        JsonNode payload = event != null && event.payload() != null && !event.payload().isNull() ? event.payload()
                : sampleOrder(eventId);
        byte[] body = json.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = connectors.sign(connector.id(), eventId, topic, body);
        WebhookIntakeService.Receipt receipt = intake.deliver(connector.id(), headers, body);
        return ResponseEntity.status(receipt.duplicate() ? HttpStatus.OK : HttpStatus.ACCEPTED)
                .body(new WebhooksController.DeliveryReceipt(receipt.inboxId(), receipt.status(),
                        receipt.originalInboxId()));
    }

    /** A Shopify-shaped cash-on-delivery order dated on the business date (fictional customer). */
    private JsonNode sampleOrder(String eventId) {
        long number = Math.abs((long) eventId.hashCode()) % 90_000 + 10_000;
        ObjectNode order = json.createObjectNode();
        order.put("id", number);
        order.put("name", "#" + number);
        order.put("created_at", clock.today() + "T10:00:00+02:00");
        order.put("updated_at", clock.today() + "T10:00:00+02:00");
        order.put("currency", "EGP");
        order.put("financial_status", "pending");
        order.putArray("payment_gateway_names").add("Cash on Delivery (COD)");
        order.put("total_price", "850.00");
        order.put("subtotal_price", "800.00");
        order.put("total_shipping_price_set", "50.00");
        ObjectNode customer = order.putObject("customer");
        customer.put("first_name", "Mock");
        customer.put("last_name", "Customer");
        ObjectNode address = order.putObject("shipping_address");
        address.put("city", "Cairo");
        address.put("country_code", "EG");
        ArrayNode lines = order.putArray("line_items");
        ObjectNode line = lines.addObject();
        line.put("sku", "SAHRA-MOCK-001");
        line.put("title", "Mock hibiscus tea (fictional)");
        line.put("quantity", 2);
        line.put("price", "400.00");
        return order;
    }
}
