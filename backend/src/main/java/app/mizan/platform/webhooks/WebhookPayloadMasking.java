package app.mizan.platform.webhooks;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;

/**
 * Masks customer personal data in a stored webhook payload before the inbox shows it (fix SEC-7). Store deliveries
 * carry the customer's name, e-mail, phone and addresses; the Integrations screen needs the delivery's shape, ids,
 * amounts and places to debug a connector, not who the customer is. The stored payload is unchanged (processing and
 * replays need it; it is redacted after {@code app.webhooks.payload-retention}).
 *
 * <ul>
 *   <li>Every value under a personal object ({@code customer}, {@code shipping_address}, {@code billing_address},
 *       {@code default_address}, {@code addresses}, {@code consignee}, {@code receiver}, {@code client}) is masked,
 *       except ids and the place fields an operator needs ({@code country}, {@code province}, {@code city},
 *       {@code governorate} and their codes) and timestamps.</li>
 *   <li>Anywhere in the payload, fields that name a person or a contact ({@code email}, {@code phone},
 *       {@code first_name}, {@code address1}, {@code customer_name}, ...) are masked.</li>
 *   <li>Not masked: Shopify's order {@code name} (the order number, such as {@code #1042}), amounts, ids, line items.
 *       A {@code name} is masked only inside a personal object.</li>
 * </ul>
 */
final class WebhookPayloadMasking {

    static final String MASK = "***";

    private static final Set<String> PERSONAL_OBJECTS = Set.of("customer", "shipping_address", "billing_address",
            "default_address", "addresses", "consignee", "receiver", "client", "recipient");

    private static final Set<String> KEPT_IN_PERSONAL = Set.of("id", "admin_graphql_api_id", "customer_id",
            "country", "country_code", "country_name", "province", "province_code", "city", "governorate",
            "governorate_code", "currency", "state", "created_at", "updated_at", "default");

    private static final Set<String> PERSONAL_FIELDS = Set.of("email", "contact_email", "customer_email", "phone",
            "mobile", "phone_number", "customer_phone", "receiver_phone", "consignee_phone", "first_name",
            "last_name", "customer_name", "receiver_name", "consignee_name", "recipient_name", "address1",
            "address2", "street", "address_line", "address_line1", "address_line2", "browser_ip", "latitude",
            "longitude", "national_id");

    private WebhookPayloadMasking() {
    }

    /** A masked copy of {@code payload}; the argument is not changed. */
    static JsonNode mask(JsonNode payload) {
        if (payload == null) {
            return null;
        }
        JsonNode copy = payload.deepCopy();
        walk(copy, false);
        return copy;
    }

    private static void walk(JsonNode node, boolean personal) {
        if (node instanceof ObjectNode object) {
            List<String> names = new ArrayList<>();
            for (Map.Entry<String, JsonNode> field : object.properties()) {
                names.add(field.getKey());
            }
            for (String name : names) {
                String key = name.toLowerCase(Locale.ROOT);
                JsonNode value = object.get(name);
                if (value.isContainer()) {
                    walk(value, personal || PERSONAL_OBJECTS.contains(key));
                } else if (!value.isNull() && (PERSONAL_FIELDS.contains(key)
                        || (personal && !KEPT_IN_PERSONAL.contains(key) && !value.isBoolean()))) {
                    object.set(name, StringNode.valueOf(MASK));
                }
            }
        } else if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                JsonNode value = array.get(i);
                if (value.isContainer()) {
                    walk(value, personal);
                } else if (personal && !value.isNull()) {
                    array.set(i, StringNode.valueOf(MASK));
                }
            }
        }
    }
}
