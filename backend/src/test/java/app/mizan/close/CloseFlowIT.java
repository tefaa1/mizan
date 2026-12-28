package app.mizan.close;

import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.session;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.ledger.TestBooks;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The month-end close end to end over HTTP on fresh EG books (docs/spec/r2b.md 12.2: CloseChecksIT, CloseTaskGuardIT,
 * RecurringJournalIT, PeriodLifecycleIT parts): checklist generation, checks with evidence, recurring journals with
 * maker-checker and accruals with day-1 reversal, waivers, soft close, close, MZ001 on a closed period's task, reopen
 * of the latest closed period only through the owner's approval, and the re-close recomputing balances.
 */
@PlatformDataTest
class CloseFlowIT {

    static final String[] PREPARER = {"close:read", "close:prepare", "journals:create"};
    static final String[] MANAGER = {"close:read", "close:prepare", "close:close", "periods:reopen",
            "journals:create", "journals:approve", "approvals:read"};
    static final String[] OWNER = {"close:read", "approvals:read", "approvals:final"};

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    final JsonMapper json = JsonMapper.builder().build();

    TestBooks books;
    UUID accountant;
    UUID manager;
    UUID ownerUser;
    UUID november;

    @BeforeEach
    void books() {
        books = TestBooks.install(context);
        accountant = createUser(books.tenant(), "accountant", "Nadia Accountant");
        manager = createUser(books.tenant(), "finance_manager", "Tarek Manager");
        ownerUser = createUser(books.tenant(), "owner", "Laila Owner");
        grant(accountant, "accountant", manager);
        grant(manager, "finance_manager", ownerUser);
        grant(ownerUser, "owner", manager);
        for (String subject : List.of("INVENTORY_TRUE_UP", "CLOSE_WAIVER", "PERIOD_REOPEN")) {
            String rules = "INVENTORY_TRUE_UP".equals(subject)
                    ? "{\"levels\": [{\"level\": 1, \"permission\": \"journals:approve\"}]}"
                    : "{\"levels\": [{\"level\": 1, \"permission\": \"approvals:final\"}]}";
            owner().sql("""
                            insert into approval_policy (id, tenant_id, entity_id, subject_type, version, effective_from,
                                                         state, rules)
                            values (:id, :t, :e, :s, 1, date '2016-01-01', 'ACTIVE', cast(:rules as jsonb))
                            """).param("id", Ids.newId()).param("t", books.tenant()).param("e", books.entity())
                    .param("s", subject).param("rules", rules).update();
        }
        owner().sql("""
                        insert into ledger.fiscal_period (id, tenant_id, entity_id, code, kind, fiscal_year, start_date,
                                                          end_date, status, created_at)
                        values (:id, :t, :e, '2026-11', 'REGULAR', 2026, date '2026-11-01', date '2026-11-30', 'OPEN',
                                now())
                        on conflict (entity_id, code) do nothing
                        """).param("id", Ids.newId()).param("t", books.tenant()).param("e", books.entity()).update();
        november = owner().sql("select id from ledger.fiscal_period where entity_id = :e and code = '2026-11'")
                .param("e", books.entity()).query(UUID.class).single();
    }

    void grant(UUID user, String role, UUID by) {
        owner().sql("""
                        insert into role_grant (id, tenant_id, user_id, role, entity_ids, valid_from, granted_by, state)
                        values (:id, :t, :u, :role, null, date '2016-01-01', :by, 'ACTIVE')
                        """).param("id", Ids.newId()).param("t", books.tenant()).param("u", user).param("role", role)
                .param("by", by).update();
    }

    JsonNode call(MockHttpServletRequestBuilder request, int status, UUID user, String... permissions)
            throws Exception {
        MvcResult result = mvc.perform(request.with(session(books.tenant(), user, List.of(books.entity()),
                        permissions)).with(xsrf()))
                .andExpect(status().is(status)).andReturn();
        String body = result.getResponse().getContentAsString();
        return body.isEmpty() ? null : json.readTree(body);
    }

    static MockHttpServletRequestBuilder postJson(String path, String body) {
        return post(path).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    JsonNode checklist() throws Exception {
        return call(get("/api/periods/" + november + "/checklist"), 200, accountant, PREPARER);
    }

    JsonNode taskOf(JsonNode checklist, String key) {
        for (JsonNode t : checklist.path("tasks")) {
            if (key.equals(t.path("taskKey").asString())) {
                return t;
            }
        }
        throw new AssertionError("no task " + key);
    }

    JsonNode procedure(String name, int status) throws Exception {
        return call(postJson("/api/periods/" + november + "/procedures/" + name, "{}"), status, accountant, PREPARER);
    }

    JsonNode taskTransition(JsonNode task, String to, String reason, int status) throws Exception {
        return call(postJson("/api/close-tasks/" + task.path("id").asString() + "/transitions",
                        "{\"to\": \"" + to + "\", \"reason\": " + (reason == null ? "null" : "\"" + reason + "\"")
                                + "}").header("If-Match", "\"" + task.path("version").asInt() + "\""), status,
                accountant, PREPARER);
    }

    JsonNode periodTransition(UUID period, String to, String reason, int status, UUID user, String... perms)
            throws Exception {
        int version = owner().sql("select version from ledger.fiscal_period where id = :id").param("id", period)
                .query(Integer.class).single();
        return call(postJson("/api/periods/" + period + "/transitions",
                        "{\"to\": \"" + to + "\", \"reason\": \"" + reason + "\"}")
                        .header("If-Match", "\"" + version + "\""), status, user, perms);
    }

    void decide(UUID request, UUID decider, String permission) throws Exception {
        MvcResult current = mvc.perform(get("/api/approval-requests/" + request)
                        .with(session(books.tenant(), decider, List.of(books.entity()), "approvals:read", permission)))
                .andExpect(status().isOk()).andReturn();
        call(postJson("/api/approval-requests/" + request + "/decisions", "{\"decision\": \"APPROVE\"}")
                .header("If-Match", current.getResponse().getHeader("ETag")), 200, decider, "approvals:read",
                permission);
    }

    void postAllPending() {
        owner().sql("update ledger.business_event set status = 'POSTED', posted_at = now(), last_error = null where entity_id = :e "
                + "and status in ('PENDING', 'FAILED')").param("e", books.entity()).update();
    }

    String periodStatus(UUID period) {
        return owner().sql("select status from ledger.fiscal_period where id = :id").param("id", period)
                .query(String.class).single();
    }

    @Test
    void theChecklistIsGeneratedOnceFromTheEgTemplate() throws Exception {
        JsonNode first = checklist();
        assertThat(first.path("tasks")).hasSize(17);
        assertThat(first.path("period").path("code").asString()).isEqualTo("2026-11");
        assertThat(taskOf(first, "check.events_posted").path("dueOn").asString()).startsWith("2026-12-0");
        checklist();
        assertThat(owner().sql("select count(*) from close.close_task where period_id = :p").param("p", november)
                .query(Long.class).single()).isEqualTo(17);
        UUID opening = owner().sql("select id from ledger.fiscal_period where entity_id = :e and kind = 'OPENING'")
                .param("e", books.entity()).query(UUID.class).single();
        call(get("/api/periods/" + opening + "/checklist"), 404, accountant, PREPARER);
        call(get("/api/periods/" + november + "/checklist"), 403, accountant, "ledger:read");
    }

    @Test
    void checksReportEvidenceAndBlockTheTasksTheyFail() throws Exception {
        owner().sql("""
                        insert into ledger.business_event (id, tenant_id, entity_id, event_type, event_key, document_date,
                                                           source_module, source_type, source_id, payload, status,
                                                           created_at)
                        values (:id, :t, :e, 'OrderDelivered', 'OrderDelivered:CLS-TEST-1', date '2026-11-15',
                                'commerce', 'shipment', :id, '{}', 'FAILED', now())
                        """).param("id", Ids.newId()).param("t", books.tenant()).param("e", books.entity()).update();
        JsonNode run = procedure("CHECKS", 200);
        Map<String, JsonNode> byKey = new java.util.HashMap<>();
        run.path("checks").forEach(c -> byKey.put(c.path("checkKey").asString(), c));
        assertThat(byKey).hasSize(12);
        assertThat(byKey.get("events_posted").path("status").asString()).isEqualTo("FAIL");
        assertThat(byKey.get("events_posted").path("violations").asLong()).isEqualTo(1);
        assertThat(byKey.get("events_posted").path("evidence").get(0).path("kind").asString())
                .isEqualTo("BUSINESS_EVENT");
        assertThat(byKey.get("trial_balance").path("status").asString()).isEqualTo("PASS");
        assertThat(byKey.get("inventory_true_up").path("status").asString()).isEqualTo("NOT_APPLICABLE");
        assertThat(byKey.get("journals_numbered").path("status").asString()).isEqualTo("PASS");
        JsonNode list = checklist();
        assertThat(taskOf(list, "check.events_posted").path("state").asString()).isEqualTo("BLOCKED");
        assertThat(taskOf(list, "check.trial_balance").path("state").asString()).isEqualTo("DONE");
        assertThat(list.path("readiness").path("softClose").path("ready").asBoolean()).isFalse();
        // a human cannot finish a failed check (MZ024 check_not_passed)
        JsonNode refused = taskTransition(taskOf(list, "check.events_posted"), "DONE", null, 409);
        assertThat(refused.path("code").asString()).isEqualTo("close_task_transition_refused");
        assertThat(refused.toString()).doesNotContain("MZ024");
        // stale and missing If-Match
        call(postJson("/api/close-tasks/" + taskOf(list, "manual.late_postings_reviewed").path("id").asString()
                + "/transitions", "{\"to\": \"DONE\"}"), 428, accountant, PREPARER);
        postAllPending();
        JsonNode again = procedure("CHECKS", 200);
        assertThat(again.path("checks").findValuesAsString("status")).doesNotContain("FAIL");
    }

    /** M14: the accrual of November is posted in December, after revision 2 retired revision 1. */
    @Test
    void aRevisionInForceInThePeriodStillAccruesAfterItsSuccessor() throws Exception {
        String body = """
                {"code": "RENT-REV", "nameEn": "Store rent", "nameAr": "إيجار المخزن", "kind": "ACCRUAL",
                 "currency": "EGP", "dayOfPeriod": 31, "autoReverse": false,
                 "lines": [{"accountId": "%s", "side": "DEBIT", "amountMinor": 4500000},
                           {"accountId": "%s", "side": "CREDIT", "amountMinor": 4500000}],
                 "effectiveFrom": "%s"}""";
        for (String from : List.of("2026-11-01", "2026-12-01")) {
            String amount = from.equals("2026-11-01") ? "4500000" : "9900000";
            JsonNode draft = call(postJson("/api/recurring-journals", body.formatted(books.account("5300"),
                    books.account("1110"), from).replace("4500000", amount)), 201, accountant, PREPARER);
            call(postJson("/api/recurring-journals/" + draft.path("id").asString() + "/transitions",
                    "{\"to\": \"ACTIVE\"}").header("If-Match", "\"0\""), 200, manager, MANAGER);
        }
        procedure("ACCRUALS", 200);
        assertThat(owner().sql("select payload -> 'lines' -> 0 ->> 'amountMinor' from ledger.business_event "
                + "where entity_id = :e and event_key like 'RecurringJournalPosted:%:RENT-REV:2026-11'")
                .param("e", books.entity()).query(String.class).single()).isEqualTo("4500000");
    }

    @Test
    void recurringJournalsNeedACheckerAndAccrualsPostOnceWithADayOneReversal() throws Exception {
        String body = """
                {"code": "RENT-STORE", "nameEn": "Store rent", "nameAr": "إيجار المخزن", "kind": "ACCRUAL",
                 "currency": "EGP", "dayOfPeriod": 31, "autoReverse": true,
                 "lines": [{"accountId": "%s", "side": "DEBIT", "amountMinor": 4500000, "description": "rent"},
                           {"accountId": "%s", "side": "CREDIT", "amountMinor": 4500000}],
                 "effectiveFrom": "2026-11-01"}
                """.formatted(books.account("5300"), books.account("1110"));
        JsonNode draft = call(postJson("/api/recurring-journals", body), 201, accountant, PREPARER);
        assertThat(draft.path("state").asString()).isEqualTo("DRAFT");
        assertThat(draft.path("revision").asInt()).isEqualTo(1);
        String unbalanced = body.replace("\"amountMinor\": 4500000}", "\"amountMinor\": 4400000}");
        assertThat(call(postJson("/api/recurring-journals", unbalanced), 422, accountant, PREPARER).path("code")
                .asString()).isEqualTo("unbalanced_journal_request");
        String depreciation = body.replace("\"ACCRUAL\"", "\"DEPRECIATION\"");
        String mode = owner().sql("select mode from legal_entity where id = :e").param("e", books.entity())
                .query(String.class).single();
        if (!"BOOKS".equals(mode)) {
            assertThat(call(postJson("/api/recurring-journals", depreciation), 409, accountant, PREPARER).path("code")
                    .asString()).isEqualTo("books_mode_required");
        }
        String activate = "/api/recurring-journals/" + draft.path("id").asString() + "/transitions";
        JsonNode self = call(postJson(activate, "{\"to\": \"ACTIVE\"}").header("If-Match", "\"0\""), 409,
                accountant, "journals:approve");
        assertThat(self.path("code").asString()).isEqualTo("segregation_of_duties");
        assertThat(self.path("rule").asString()).isEqualTo("self_activation");
        JsonNode active = call(postJson(activate, "{\"to\": \"ACTIVE\"}").header("If-Match", "\"0\""), 200, manager,
                MANAGER);
        assertThat(active.path("state").asString()).isEqualTo("ACTIVE");
        // an active template is frozen in the database (MZ008)
        Throwable frozen = org.assertj.core.api.Assertions.catchThrowable(() -> owner()
                .sql("update close.recurring_journal set name_en = 'x' where id = :id")
                .param("id", UUID.fromString(draft.path("id").asString())).update());
        assertThat(app.mizan.platform.tenancy.TestTenants.sqlState(frozen)).isEqualTo("MZ008");

        // FX before accruals is out of order
        assertThat(procedure("FX_REVALUATION", 409).path("code").asString()).isEqualTo("procedure_out_of_order");
        JsonNode accruals = procedure("ACCRUALS", 200);
        List<String> keys = new ArrayList<>();
        accruals.path("eventKeys").forEach(k -> keys.add(k.asString()));
        assertThat(keys).containsExactly("RecurringJournalPosted:EG01:RENT-STORE:2026-11",
                "RecurringJournalReversed:EG01:RENT-STORE:2026-11");
        assertThat(accruals.path("alreadyPosted").asBoolean()).isFalse();
        assertThat(eventDate(keys.get(0))).isEqualTo(LocalDate.of(2026, 11, 30));
        assertThat(eventDate(keys.get(1))).isEqualTo(LocalDate.of(2026, 12, 1));
        JsonNode payload = json.readTree(owner().sql("select payload::text from ledger.business_event "
                + "where event_key = :k").param("k", keys.get(0)).query(String.class).single());
        assertThat(payload.path("lines").get(0).path("accountCode").asString()).isEqualTo("5300");
        assertThat(payload.path("reverseOn").asString()).isEqualTo("2026-12-01");
        assertThat(procedure("ACCRUALS", 200).path("alreadyPosted").asBoolean()).isTrue();
        assertThat(owner().sql("select count(*) from ledger.business_event where event_key like 'Recurring%:RENT-STORE:%'")
                .query(Long.class).single()).isEqualTo(2);
        assertThat(taskOf(checklist(), "procedure.accruals").path("state").asString()).isEqualTo("IN_PROGRESS");
        postAllPending();
        assertThat(taskOf(checklist(), "procedure.accruals").path("state").asString()).isEqualTo("DONE");
        JsonNode fx = procedure("FX_REVALUATION", 200);
        assertThat(fx.path("taskState").asString()).isEqualTo("DONE");
        assertThat(fx.path("summary").path("note").asString()).isEqualTo("nothing to revalue");
    }

    LocalDate eventDate(String key) {
        return owner().sql("select document_date from ledger.business_event where event_key = :k").param("k", key)
                .query(LocalDate.class).single();
    }

    @Test
    void softCloseCloseReopenAndReclose() throws Exception {
        JsonNode list = checklist();
        // blocked: procedures not done
        JsonNode blocked = periodTransition(november, "SOFT_CLOSED", "month end", 409, manager, MANAGER);
        assertThat(blocked.path("code").asString()).isEqualTo("close_blocked");
        assertThat(blocked.path("blockers").findValuesAsString("taskKey")).contains("procedure.accruals");
        // the accountant may not close
        periodTransition(november, "SOFT_CLOSED", "month end", 403, accountant, PREPARER);

        procedure("ACCRUALS", 200); // nothing active: DONE at once
        procedure("FX_REVALUATION", 200);
        assertThat(procedure("INVENTORY_TRUE_UP", 409).path("code").asString()).isEqualTo("stock_snapshot_missing");
        // waive the true-up procedure and the VAT return task with the owner's approval
        for (String key : List.of("procedure.inventory_true_up", "manual.vat_return_locked")) {
            JsonNode accepted = taskTransition(taskOf(checklist(), key), "WAIVED", "no stock count this month", 202);
            UUID request = UUID.fromString(accepted.path("approvalRequestId").asString());
            assertThat(taskOf(checklist(), key).path("state").asString()).isNotEqualTo("WAIVED");
            decide(request, ownerUser, "approvals:final");
            assertThat(taskOf(checklist(), key).path("state").asString()).isEqualTo("WAIVED");
        }
        assertThat(taskTransition(taskOf(checklist(), "check.fee_vat_pending"), "WAIVED", "info only", 409)
                .path("code").asString()).isEqualTo("close_task_transition_refused");

        JsonNode soft = periodTransition(november, "SOFT_CLOSED", "month end", 200, manager, MANAGER);
        assertThat(soft.path("status").asString()).isEqualTo("SOFT_CLOSED");
        assertThat(owner().sql("select count(*) from ledger.fiscal_period where entity_id = :e and code = '2026-12'")
                .param("e", books.entity()).query(Long.class).single()).isEqualTo(1);

        JsonNode closed = periodTransition(november, "CLOSED", "month end", 200, manager, MANAGER);
        assertThat(closed.path("status").asString()).isEqualTo("CLOSED");
        assertThat(closed.path("closeCount").asInt()).isEqualTo(1);
        assertThat(closed.path("balances").path("recomputed").asBoolean()).isFalse();
        assertThat(owner().sql("select count(*) from work_item where tenant_id = :t and type = 'banking.reconcile-period'")
                .param("t", books.tenant()).query(Long.class).single()).isEqualTo(1);

        // a closed period's task never changes: MZ001 -> period-closed
        JsonNode late = taskOf(checklist(), "manual.late_postings_reviewed");
        JsonNode problem = taskTransition(late, "DONE", null, 409);
        assertThat(problem.path("type").asString()).endsWith("/problems/period-closed");

        // reopen: OPENING is never the latest closed; November goes through the owner's approval
        UUID opening = owner().sql("select id from ledger.fiscal_period where entity_id = :e and kind = 'OPENING'")
                .param("e", books.entity()).query(UUID.class).single();
        assertThat(periodTransition(opening, "REOPENED", "fix opening", 409, manager, MANAGER).path("rule")
                .asString()).isEqualTo("not_latest_closed");
        JsonNode reopen = periodTransition(november, "REOPENED", "late supplier invoice", 202, manager, MANAGER);
        UUID request = UUID.fromString(reopen.path("approvalRequestId").asString());
        assertThat(periodStatus(november)).isEqualTo("CLOSED");
        decide(request, ownerUser, "approvals:final");
        assertThat(periodStatus(november)).isEqualTo("REOPENED");

        JsonNode reclosed = periodTransition(november, "CLOSED", "corrected", 200, manager, MANAGER);
        assertThat(reclosed.path("balances").path("recomputed").asBoolean()).isTrue();
        assertThat(reclosed.path("closeCount").asInt()).isEqualTo(2);
        assertThat(checklist().path("period").path("isLatestClosed").asBoolean()).isTrue();
    }
}
