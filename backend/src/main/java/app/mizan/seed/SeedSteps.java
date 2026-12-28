package app.mizan.seed;

import app.mizan.intake.IntakeApi;
import app.mizan.intake.StatementKind;
import app.mizan.platform.party.Parties;
import app.mizan.platform.party.Party;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.webhooks.Connectors;
import app.mizan.platform.webhooks.WebhookIntake;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** What the R2 seed step classes share: personas over the real HTTP API, approvals, intake and webhook delivery. */
abstract class SeedSteps {

    /** The seed builder's hooks the R2 steps use. */
    interface Hooks {
        <V> V inSeed(java.util.concurrent.Callable<V> work);

        void drain();

        int settle();

        void upload(String fileName, String contentType, byte[] bytes, StatementKind kind, UUID counterparty);

        void upload(UUID entity, String fileName, String contentType, byte[] bytes, StatementKind kind,
                UUID counterparty);

        void storeSample(String name, String contentType, byte[] bytes, String description, String tourStep);

        void storeSample(UUID entity, String name, String contentType, byte[] bytes, String description,
                String tourStep);
    }

    final SeedHttp http;
    final JdbcClient jdbc;
    final JsonMapper json;
    final IntakeApi intake;
    final Parties parties;
    final Connectors connectors;
    final WebhookIntake webhooks;
    Hooks h;
    /** The tenant and entity the steps work on; {@code primaryEntity}: the entity a session starts in. */
    UUID tenant = SeedIds.TENANT;
    UUID entity = SeedIds.EG01;
    boolean primaryEntity = true;

    SeedSteps(SeedHttp http, JdbcClient jdbc, JsonMapper json, IntakeApi intake, Parties parties,
            Connectors connectors, WebhookIntake webhooks) {
        this.http = http;
        this.jdbc = jdbc;
        this.json = json;
        this.intake = intake;
        this.parties = parties;
        this.connectors = connectors;
        this.webhooks = webhooks;
    }

    // --- helpers -------------------------------------------------------------------------------------------------

    SeedHttp.As as(String persona, LocalDate date) {
        SeedHttp.As as = http.as(tenant, persona).on(date);
        return primaryEntity ? as : as.entity(entity);
    }

    static LocalDate d(int month, int day) {
        return LocalDate.of(2026, month, day);
    }

    ObjectNode o(Object... kv) {
        ObjectNode n = json.createObjectNode();
        for (int i = 0; i < kv.length; i += 2) {
            n.set((String) kv[i], json.valueToTree(kv[i + 1]));
        }
        return n;
    }

    static List<JsonNode> items(JsonNode body) {
        JsonNode list = body.isArray() ? body : body.has("items") ? body.get("items")
                : body.has("content") ? body.get("content") : body.path("rows");
        List<JsonNode> out = new ArrayList<>();
        list.forEach(out::add);
        return out;
    }

    UUID partyId(String code) {
        return h.inSeed(() -> parties.findByCode(code).map(Party::id)
                .orElseThrow(() -> new IllegalStateException("The seed has no party " + code)));
    }

    UUID ledgerAccount(String code) {
        return h.inSeed(() -> jdbc.sql("select id from ledger.v_account where entity_id = :e and code = :c")
                .param("e", entity).param("c", code).query(UUID.class).optional()
                .orElseThrow(() -> new IllegalStateException("entity has no ledger account " + code)));
    }

    UUID userId(String persona) {
        return h.inSeed(() -> jdbc.sql("select id from app_user where persona_key = :p").param("p", persona)
                .query(UUID.class).single());
    }

    <V> V waitFor(String what, java.util.function.Supplier<V> probe, Predicate<V> done) {
        for (int i = 0; i < 120; i++) {
            V value = probe.get();
            if (value != null && done.test(value)) {
                return value;
            }
            h.drain();
            h.settle();
            sleep(250);
        }
        throw new IllegalStateException("Seed step: " + what + " did not happen");
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    JsonNode bill(String vendorInvoiceNumber) {
        return waitFor("bill " + vendorInvoiceNumber, () -> {
            for (JsonNode b : items(as("accountant", null).get("/api/bills", Map.of("q", vendorInvoiceNumber,
                    "size", 200)))) {
                if (vendorInvoiceNumber.equals(b.path("vendorInvoiceNumber").asString(""))) {
                    return as("accountant", null).get("/api/bills/" + b.get("id").asString());
                }
            }
            return null;
        }, b -> true);
    }

    JsonNode pendingApproval(String subjectType, String subjectId) {
        return waitFor("a pending " + subjectType + " approval of " + subjectId, () -> {
            for (JsonNode a : items(as("owner", null).get("/api/approval-requests",
                    Map.of("state", "PENDING", "subjectType", subjectType, "size", 200)))) {
                if (subjectId.equals(a.path("subjectId").asString(""))) {
                    return a;
                }
            }
            return null;
        }, a -> true);
    }

    /** Decides the next level of the subject's pending approval as {@code persona} on {@code date}. */
    JsonNode approve(String subjectType, String subjectId, String persona, LocalDate date, boolean stepUp,
            JsonNode evidence) {
        JsonNode a = pendingApproval(subjectType, subjectId);
        SeedHttp.As who = as(persona, date);
        if (stepUp) {
            who.steppedUp();
        }
        ObjectNode body = o("decision", "APPROVE");
        if (evidence != null) {
            body.set("evidence", evidence);
        }
        JsonNode decided = who.post("/api/approval-requests/" + a.get("id").asString() + "/decisions", body,
                a.get("version").asString());
        h.drain();
        h.settle();
        return decided;
    }

    void install(String name, StatementKind kind, String counterparty, String resource, String sampleName,
            byte[] sample) {
        try (var in = SeedSteps.class.getClassLoader().getResourceAsStream(resource)) {
            install(name, kind, counterparty, json.readTree(in), sampleName, sample);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    void install(String name, StatementKind kind, String counterparty, JsonNode dsl, String sampleName, byte[] sample) {
        UUID party = counterparty == null ? null : parties.findByCode(counterparty).map(Party::id).orElseThrow();
        intake.installActiveTemplate(new IntakeApi.TemplateInstall(name, kind, party, dsl, sampleName, sample));
    }

    void deliver(UUID connectorId, String topic, String idKey, ObjectNode body) {
        send(connectorId, topic, idKey, body);
        h.drain();
    }

    /** Delivers without waiting for the processing. */
    void send(UUID connectorId, String topic, String idKey, ObjectNode body) {
        String eventId = UUID.nameUUIDFromBytes(idKey.getBytes(StandardCharsets.UTF_8)).toString();
        byte[] bytes = json.writeValueAsBytes(body);
        EntityScope.runWithAll(tenant, () -> {
            Map<String, String> headers = connectors.sign(connectorId, eventId, topic, bytes);
            webhooks.receive(connectorId, headers, bytes);
        });
    }
}
