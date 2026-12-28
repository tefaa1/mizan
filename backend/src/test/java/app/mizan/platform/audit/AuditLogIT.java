package app.mizan.platform.audit;

import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.inTenant;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.session;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.tenancy.TenantNotBoundException;
import app.mizan.platform.web.PageResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@PlatformDataTest
class AuditLogIT {

    @Autowired
    AuditLog auditLog;

    @Autowired
    JdbcAuditLog reader;

    @Autowired
    MockMvc mvc;

    @Autowired
    PlatformTransactionManager transactionManager;

    UUID tenantA;
    UUID tenantB;
    UUID alice;
    UUID bob;

    @BeforeEach
    void setUp() {
        tenantA = createTenant("REAL");
        tenantB = createTenant("REAL");
        alice = createUser(tenantA, "accountant", "Alice Accountant");
        bob = createUser(tenantB, "accountant", "Bob Accountant");
    }

    @Test
    void recordsAnEventInTheBoundTenantWithItsActorAndData() {
        Instant before = Instant.now();

        TenantContext.runAs(tenantA, () -> auditLog.record(Actor.human(alice), "invoice.issued", "invoice", "INV-1",
                "Issued invoice INV-1", Map.of("total", "1250.00", "lines", 3, "customer", Map.of("code", "C-9"))));

        Map<String, Object> row = owner().sql("""
                        select tenant_id, at, actor_user_id, actor_kind, actor_role, action, subject_type, subject_id,
                               summary, data::text as data, entity_id, correlation_id, created_xid is not null as has_xid,
                               chain_seq, hash
                        from audit_event where tenant_id = :t
                        """)
                .param("t", tenantA).query().singleRow();
        assertThat(row).containsEntry("tenant_id", tenantA)
                .containsEntry("actor_user_id", alice)
                .containsEntry("actor_kind", "HUMAN")
                .containsEntry("action", "invoice.issued")
                .containsEntry("subject_type", "invoice")
                .containsEntry("subject_id", "INV-1")
                .containsEntry("summary", "Issued invoice INV-1")
                .containsEntry("has_xid", true);
        assertThat(row.get("entity_id")).as("a tenant-wide event").isNull();
        assertThat(row.get("actor_role")).isNull();
        assertThat(row.get("correlation_id")).as("no request, no job").isNull();
        assertThat(row.get("chain_seq")).as("chained from R2").isNull();
        assertThat(row.get("hash")).isNull();
        assertThat(row.get("data").toString())
                .contains("\"total\": \"1250.00\"", "\"lines\": 3", "\"customer\": {\"code\": \"C-9\"}");
        Instant at = ((java.sql.Timestamp) row.get("at")).toInstant();
        assertThat(at).isBetween(before.minusSeconds(1), Instant.now().plusSeconds(1));
    }

    @Test
    void withoutAnExplicitActorTheCurrentActorIsUsed() {
        // no signed-in user on this thread: the platform itself acts
        TenantContext.runAs(tenantA, () -> auditLog.record("stock.recount", "warehouse", "W1", "Nightly recount", null));

        Map<String, Object> row = owner().sql("select actor_kind, actor_user_id, data::text as data from audit_event where tenant_id = :t")
                .param("t", tenantA).query().singleRow();
        assertThat(row).containsEntry("actor_kind", "SYSTEM").containsEntry("data", "{}");
        assertThat(row.get("actor_user_id")).isNull();
    }

    @Test
    void recordingNeedsABoundTenant() {
        assertThatThrownBy(() -> auditLog.record(Actor.rule(), "x.y", "thing", "1", "No tenant", Map.of()))
                .isInstanceOf(TenantNotBoundException.class)
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theEventIsPartOfTheCallersTransaction() {
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);

        inTenant(transactions, tenantA, status -> {
            auditLog.record(Actor.ai(), "order.suggested", "order", "O-1", "Suggested a reorder", Map.of());
            status.setRollbackOnly();
            return null;
        });

        assertThat(owner().sql("select count(*) from audit_event where tenant_id = :t").param("t", tenantA)
                .query(Long.class).single()).isZero();
    }

    @Test
    void findFiltersPagesAndListsNewestFirst() {
        TenantContext.runAs(tenantA, () -> {
            for (int i = 1; i <= 5; i++) {
                auditLog.record(Actor.human(alice), "order.updated", "order", "O-7", "Change " + i, Map.of("n", i));
            }
            auditLog.record(Actor.rule(), "order.flagged", "order", "O-7", "Credit hold", Map.of());
            auditLog.record(Actor.human(alice), "order.updated", "order", "O-8", "Other order", Map.of());
        });
        TenantContext.runAs(tenantB, () -> auditLog.record(Actor.human(bob), "order.updated", "order", "O-7",
                "Same id, other tenant", Map.of()));

        PageResponse<AuditEventDto> first = find(tenantA, new AuditFilter("order", "O-7", null, null), 0, 4);
        PageResponse<AuditEventDto> second = find(tenantA, new AuditFilter("order", "O-7", null, null), 1, 4);
        PageResponse<AuditEventDto> rules = find(tenantA, new AuditFilter("order", null, null, "rule"), 0, 10);
        PageResponse<AuditEventDto> updates = find(tenantA, new AuditFilter(null, null, "order.updated", null), 0, 10);

        assertThat(first.total()).isEqualTo(6);
        assertThat(first.items()).extracting(AuditEventDto::summary)
                .containsExactly("Credit hold", "Change 5", "Change 4", "Change 3");
        assertThat(second.items()).extracting(AuditEventDto::summary).containsExactly("Change 2", "Change 1");
        assertThat(first.items().get(1).actorName()).isEqualTo("Alice Accountant");
        assertThat(first.items().get(1).actorUserId()).isEqualTo(alice);
        assertThat(first.items().get(1).data()).containsEntry("n", 5);
        assertThat(first.items().getFirst().actorName()).isNull();
        assertThat(rules.items()).extracting(AuditEventDto::action).containsExactly("order.flagged");
        assertThat(updates.total()).isEqualTo(6);
        assertThat(find(tenantB, AuditFilter.all(), 0, 10).items()).extracting(AuditEventDto::summary)
                .containsExactly("Same id, other tenant");
    }

    @Test
    void theAuditEndpointListsTheCallersTenantOnly() throws Exception {
        TenantContext.runAs(tenantA, () -> auditLog.record(Actor.human(alice), "payment.received", "invoice", "INV-2",
                "Payment of 500.00 received", Map.of("amount", "500.00")));
        TenantContext.runAs(tenantB, () -> auditLog.record(Actor.human(bob), "payment.received", "invoice", "INV-2",
                "Other tenant's payment", Map.of()));

        mvc.perform(get("/api/audit").param("entityType", "invoice").param("entityId", "INV-2")
                        .with(session(tenantA, alice, "audit:read")))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(50))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].summary").value("Payment of 500.00 received"))
                .andExpect(jsonPath("$.items[0].actorKind").value("HUMAN"))
                .andExpect(jsonPath("$.items[0].actorName").value("Alice Accountant"))
                .andExpect(jsonPath("$.items[0].data.amount").value("500.00"))
                .andExpect(jsonPath("$.items[0].at").isNotEmpty());
    }

    @Test
    void entityEventsAreVisibleOnlyInsideTheirEntityScope() throws Exception {
        UUID eg01 = createEntity(tenantA, "EG01");
        UUID eg02 = createEntity(tenantA, "EG02");
        // writing an entity's event needs the entity in scope (the entity_scope policy checks inserts too)
        EntityScope.runWithAll(tenantA, () -> {
            auditLog.recordForEntity(eg01, Actor.human(alice, "accountant"), "golive.prepared", "legal_entity",
                    eg01.toString(), "EG01 prepared", Map.of());
            auditLog.recordForEntity(eg02, Actor.human(alice, "accountant"), "golive.prepared", "legal_entity",
                    eg02.toString(), "EG02 prepared", Map.of());
            auditLog.record(Actor.human(alice), "settings.changed", "tenant", tenantA.toString(), "Tenant-wide", Map.of());
        });

        assertThat(owner().sql("select actor_role from audit_event where tenant_id = :t and entity_id = :e")
                .param("t", tenantA).param("e", eg01).query(String.class).single()).isEqualTo("accountant");
        mvc.perform(get("/api/audit-events").with(session(tenantA, alice, List.of(eg01), "audit:read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[*].summary").value(containsInAnyOrder("EG01 prepared", "Tenant-wide")))
                .andExpect(jsonPath("$.items[?(@.summary == 'EG01 prepared')].legalEntityId").value(eg01.toString()))
                .andExpect(jsonPath("$.items[?(@.summary == 'EG01 prepared')].actorRole").value("accountant"));
        mvc.perform(get("/api/audit-events").with(session(tenantA, alice, "audit:read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].summary").value("Tenant-wide"));
    }

    @Test
    void requestsGiveTheirEventsACorrelationId() throws Exception {
        String correlationId = UUID.randomUUID().toString();
        mvc.perform(get("/api/audit-events").header("X-Correlation-Id", correlationId)
                        .with(session(tenantA, alice, "audit:read")))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Correlation-Id", correlationId));
        mvc.perform(get("/api/audit-events").header("X-Correlation-Id", "not-a-uuid\nforged log line")
                        .with(session(tenantA, alice, "audit:read")))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Correlation-Id", matchesPattern("[0-9a-f-]{36}")));
    }

    @Test
    void theAuditEndpointRequiresThePermission() throws Exception {
        mvc.perform(get("/api/audit").with(session(tenantA, alice, "demo:reset")))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("forbidden"));
        mvc.perform(get("/api/audit"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void theAuditEndpointValidatesPaging() throws Exception {
        mvc.perform(get("/api/audit").param("size", "500").with(session(tenantA, alice, "audit:read")))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("validation_failed"))
                .andExpect(jsonPath("$.errors[0].field").value("size"));
        mvc.perform(get("/api/audit").param("page", "first").with(session(tenantA, alice, "audit:read")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("page"))
                .andExpect(jsonPath("$.errors[0].message").value("must be a number"));
    }

    @Test
    void auditEventsPageByCursorNewestFirst() throws Exception {
        for (int i = 1; i <= 5; i++) {
            String n = String.valueOf(i);
            TenantContext.runAs(tenantA, () -> auditLog.record(Actor.human(alice), "test.paged", "test", n,
                    "Event " + n, Map.of()));
        }
        TenantContext.runAs(tenantB, () -> auditLog.record(Actor.human(bob), "test.paged", "test", "B",
                "Other tenant", Map.of()));
        AuditFilter paged = new AuditFilter(null, null, "test.paged", null);

        List<String> walked = new java.util.ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            String current = cursor;
            AuditEventPage page = TenantContext.callAs(tenantA, () -> reader.findPage(paged, current, 0, 2));
            assertThat(page.total()).isEqualTo(5);
            page.items().forEach(item -> walked.add(item.summary()));
            cursor = page.nextCursor();
            pages++;
        } while (cursor != null && pages < 10);

        assertThat(pages).isEqualTo(3);
        assertThat(walked).containsExactly("Event 5", "Event 4", "Event 3", "Event 2", "Event 1");

        String first = TenantContext.callAs(tenantA, () -> reader.findPage(paged, null, 0, 2)).nextCursor();
        mvc.perform(get("/api/audit-events").param("action", "test.paged").param("size", "2").param("cursor", first)
                        .with(session(tenantA, alice, "audit:read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].summary").value(org.hamcrest.Matchers.contains("Event 3", "Event 2")))
                .andExpect(jsonPath("$.total").value(5))
                .andExpect(jsonPath("$.nextCursor").isString());
        mvc.perform(get("/api/audit-events").param("cursor", "not-a-cursor")
                        .with(session(tenantA, alice, "audit:read")))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("invalid_cursor"));
    }

    private PageResponse<AuditEventDto> find(UUID tenantId, AuditFilter filter, int page, int size) {
        try {
            return TenantContext.callAs(tenantId, () -> reader.find(filter, page, size));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
