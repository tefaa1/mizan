package app.mizan.postingrules.internal;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.ledger.EgEventPayloads;
import app.mizan.ledger.TestBooks;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalState;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.TestJobRunners;
import app.mizan.platform.tenancy.PlatformDataTest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * r2b P3 and the RULESET_ACTIVATION subject: a custom draft that books delivery revenue to another account is
 * simulated over November (TB diff, read only), MZ023 refuses a retroactive date, the approval activates it, supersedes
 * the system version and the repost job moves November's event to the new version (generation 2).
 */
@PlatformDataTest
class RulesetSimulationIT {

    @Autowired
    ApplicationContext context;

    @Autowired
    BusinessEvents events;

    @Autowired
    RulesetEditor editor;

    @Autowired
    LegalEntities entities;

    @Autowired
    JsonMapper json;

    TestBooks books;

    @BeforeEach
    void setUp() {
        books = TestBooks.install(context);
    }

    void runWorker() {
        JobHandler worker = (JobHandler) context.getBean("postEventsHandler");
        JobHandler numbering = (JobHandler) context.getBean("numberJournalsHandler");
        while (TestJobRunners.runDue(context, worker, numbering, editor) > 0) {
            // drain
        }
    }

    @Test
    void simulateProposeActivateAndRepost() {
        UUID event = asSystem(books.transactions(), books.tenant(), s -> events.submit(BusinessEventDraft.of(
                books.entity(), "OrderDelivered", EgEventPayloads.DAY, "test", "test", Ids.newId(),
                books.payloads().orderDelivered(Ids.newId(), "RSIM1", 1))));
        runWorker();
        UUID system = owner().sql("select id from posting.posting_ruleset where entity_id = :e and code = 'EG-SYSTEM'")
                .param("e", books.entity()).query(UUID.class).single();
        // a draft: OrderDelivered revenue to SALES -> another revenue account by code
        JsonNode base = json.readTree(owner().sql("select definition::text from posting.posting_ruleset where id = :id")
                .param("id", system).query(String.class).single());
        ObjectNode def = (ObjectNode) base.deepCopy();
        def.put("code", "EG01-CUSTOM");
        String text = def.toString().replaceFirst("\"systemKey\":\"SALES\"", "\"code\":\"4200\"");
        UUID draft = Ids.newId();
        owner().sql("""
                        insert into posting.posting_ruleset (id, tenant_id, entity_id, code, version_no, name_en, name_ar,
                            country_pack, kind, purpose, state, definition, definition_sha256, based_on_id, created_at)
                        values (:id, :t, :e, 'EG01-CUSTOM', 1, 'c', 'c', 'EG', 'CUSTOM', 'STANDARD', 'DRAFT',
                                cast(:d as jsonb), :sha, :base, now())
                        """).param("id", draft).param("t", books.tenant()).param("e", books.entity()).param("d", text)
                .param("sha", CanonicalJson.sha256(json, json.readTree(text))).param("base", system).update();
        UUID nov = owner().sql("select id from ledger.fiscal_period where entity_id = :e and code = '2026-11'")
                .param("e", books.entity()).query(UUID.class).single();
        LegalEntity entity = asSystem(books.transactions(), books.tenant(), s -> entities.find(books.entity())).orElseThrow();
        RulesetEditor.Row row = new RulesetEditor.Row();
        row.id = draft;
        row.entityId = books.entity();
        row.code = "EG01-CUSTOM";
        row.versionNo = 1;
        row.sha = CanonicalJson.sha256(json, json.readTree(text));
        row.definition = json.readTree(text);
        ObjectNode result = asSystem(books.transactions(), books.tenant(), s -> editor.simulate(entity, row, nov));
        assertThat(result.path("failedEvents").size()).as(result.toString()).isZero();
        assertThat(result.path("changedEvents").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(result.path("accounts").size()).isGreaterThanOrEqualTo(2);
        long journals = owner().sql("select count(*) from ledger.journal where business_event_id = :e")
                .param("e", event).query(Long.class).single();
        assertThat(journals).isOne();

        // MZ023: November is soft closed -> retroactive
        owner().sql("update ledger.fiscal_period set status = 'SOFT_CLOSED', soft_closed_at = now() where id = :id")
                .param("id", nov).update();
        assertThatThrownBy(() -> owner().sql("""
                        update posting.posting_ruleset set state = 'PROPOSED', effective_from = '2026-11-01'
                        where id = :id""").param("id", draft).update())
                .satisfies(e -> assertThat(RulesetEditor.effectiveDateRule(e)).isEqualTo("retroactive"));
        owner().sql("update ledger.fiscal_period set status = 'OPEN', soft_closed_at = null where id = :id")
                .param("id", nov).update();
        owner().sql("update posting.posting_ruleset set state = 'PROPOSED', effective_from = '2026-11-01' where id = :id")
                .param("id", draft).update();

        ApprovalRequestView request = new ApprovalRequestView(Ids.newId(), books.entity(), "RULESET_ACTIVATION", draft,
                null, null, null, null, 1, 1, ApprovalState.APPROVED, "activate", json.createObjectNode()
                .put("definitionSha256", row.sha), Instant.now(), Instant.now(), 0, null, null);
        asSystem(books.transactions(), books.tenant(), s -> {
            editor.onApproved(request, null);
            return null;
        });
        assertThat(owner().sql("select state || ' ' || effective_to from posting.posting_ruleset where id = :id")
                .param("id", system).query(String.class).single()).isEqualTo("SUPERSEDED 2026-10-31");
        runWorker();
        Map<String, Object> live = owner().sql("""
                        select j.generation, j.ruleset_id from ledger.journal j
                        where j.business_event_id = :e order by j.generation desc limit 1
                        """).param("e", event).query().singleRow();
        assertThat(live).containsEntry("generation", 2).containsEntry("ruleset_id", draft);
        assertThat(books.ledgerInvariants()).allSatisfy((check, violations) ->
                assertThat(violations).as(check).isIn(0L, null));
        assertThat(LocalDate.of(2026, 11, 1)).isNotNull();
    }
}
