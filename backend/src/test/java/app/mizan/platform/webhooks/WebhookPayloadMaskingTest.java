package app.mizan.platform.webhooks;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Fix SEC-7: the inbox shows a delivery's shape, ids, amounts and places, not the customer's personal data. */
class WebhookPayloadMaskingTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void masksTheCustomerAndTheAddressesButKeepsTheOrder() {
        JsonNode payload = json.readTree("""
                {"id": 820982911946154508, "name": "#1042", "email": "mona@example.com", "phone": "+201001234567",
                 "total_price": "1250.00", "currency": "EGP", "test": false,
                 "customer": {"id": 115310627314723954, "first_name": "Mona", "last_name": "Hassan",
                              "email": "mona@example.com", "verified_email": true,
                              "default_address": {"address1": "12 Tahrir St", "city": "Cairo",
                                                  "country_code": "EG", "name": "Mona Hassan"}},
                 "shipping_address": {"name": "Mona Hassan", "address1": "12 Tahrir St", "address2": "Flat 4",
                                      "city": "Giza", "province": "Giza", "country": "Egypt", "zip": "12611",
                                      "phone": "+201001234567", "latitude": 30.01},
                 "line_items": [{"id": 1, "title": "Kaftan", "price": "1250.00", "quantity": 1}],
                 "note_attributes": [{"name": "gift", "value": "yes"}]}
                """);

        JsonNode masked = WebhookPayloadMasking.mask(payload);

        assertThat(masked.get("name").asString()).isEqualTo("#1042");
        assertThat(masked.get("id").asLong()).isEqualTo(820982911946154508L);
        assertThat(masked.get("total_price").asString()).isEqualTo("1250.00");
        assertThat(masked.get("email").asString()).isEqualTo(WebhookPayloadMasking.MASK);
        assertThat(masked.get("phone").asString()).isEqualTo(WebhookPayloadMasking.MASK);
        JsonNode customer = masked.get("customer");
        assertThat(customer.get("id").asLong()).isEqualTo(115310627314723954L);
        assertThat(customer.get("first_name").asString()).isEqualTo(WebhookPayloadMasking.MASK);
        assertThat(customer.get("last_name").asString()).isEqualTo(WebhookPayloadMasking.MASK);
        assertThat(customer.get("verified_email").asBoolean()).isTrue();
        assertThat(customer.get("default_address").get("address1").asString()).isEqualTo(WebhookPayloadMasking.MASK);
        assertThat(customer.get("default_address").get("name").asString()).isEqualTo(WebhookPayloadMasking.MASK);
        assertThat(customer.get("default_address").get("city").asString()).isEqualTo("Cairo");
        JsonNode shipping = masked.get("shipping_address");
        assertThat(shipping.get("name").asString()).isEqualTo(WebhookPayloadMasking.MASK);
        assertThat(shipping.get("address2").asString()).isEqualTo(WebhookPayloadMasking.MASK);
        assertThat(shipping.get("zip").asString()).isEqualTo(WebhookPayloadMasking.MASK);
        assertThat(shipping.get("latitude").asString()).isEqualTo(WebhookPayloadMasking.MASK);
        assertThat(shipping.get("province").asString()).isEqualTo("Giza");
        assertThat(shipping.get("country").asString()).isEqualTo("Egypt");
        assertThat(masked.get("line_items").get(0).get("title").asString()).isEqualTo("Kaftan");
        assertThat(masked.get("note_attributes").get(0).get("name").asString()).isEqualTo("gift");
        // the stored payload itself is untouched
        assertThat(payload.get("email").asString()).isEqualTo("mona@example.com");
        assertThat(masked.toString()).doesNotContain("Mona", "mona@", "Tahrir", "1001234567");
    }

    @Test
    void aRedactedPayloadStaysAsItIs() {
        assertThat(WebhookPayloadMasking.mask(json.readTree("{\"redacted\": true}")).toString())
                .isEqualTo("{\"redacted\":true}");
        assertThat(WebhookPayloadMasking.mask(null)).isNull();
    }
}
