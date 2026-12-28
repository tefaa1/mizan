package app.mizan.banking;

import static app.mizan.platform.tenancy.TestTenants.owner;

import app.mizan.banking.matching.TourWorld;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.text.ArabicText;
import app.mizan.seed.generator.GeneratedWorld;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Rows other modules own, written as the database owner for the banking ITs: the ledger chart accounts and
 * remittance open items of the generator's November world (no posting engine runs in these tests), intake's
 * go-live OPENING_ITEMS bank balances, the remittance statements behind the REMIT items and the BANK statements of
 * PCB (XLSX layout: no reference column) and DTB (MT940: references and bank references).
 */
final class BankingFixtures {

    static final Instant AT = Instant.parse("2026-12-01T08:00:00Z");

    /** What the fixtures created in one tenant. */
    record World(UUID tenant, UUID entity, UUID uploader, Map<String, UUID> ledgerAccounts,
            Map<String, UUID> openItems, Map<String, UUID> parties) {
    }

    private BankingFixtures() {
    }

    static World install(UUID tenant, UUID entity, UUID uploader) {
        Map<String, UUID> parties = new LinkedHashMap<>();
        for (String code : List.of("SWIFT", "NILE", "SHIPHUB", "LOTUS", "CANAL", "PCB", "DTB")) {
            parties.put(code, owner().sql("select id from party where tenant_id = :t and code = :c")
                    .param("t", tenant).param("c", code).query(UUID.class).single());
        }
        Map<String, UUID> accounts = new LinkedHashMap<>();
        accounts.put("1110", account(tenant, entity, "1110", null, "PCB current account", "ASSET", "DEBIT", false));
        accounts.put("1120", account(tenant, entity, "1120", null, "DTB current account", "ASSET", "DEBIT", false));
        accounts.put("1210", account(tenant, entity, "1210", "REMITTANCE_IN_TRANSIT", "Remittance in transit",
                "ASSET", "DEBIT", true));
        accounts.put("2100", account(tenant, entity, "2100", "PROVIDER_PAYABLE", "Provider payable", "LIABILITY",
                "CREDIT", true));
        Map<String, UUID> items = new LinkedHashMap<>();
        Map<String, LocalDate[]> periods = new LinkedHashMap<>();
        TourWorld.world().statements().forEach(s -> periods.put(s.statementKey(),
                new LocalDate[] {s.periodStart(), s.periodEnd()}));
        for (TourWorld.Item item : TourWorld.items()) {
            UUID id = Ids.newId();
            owner().sql("""
                            insert into ledger.open_item (id, tenant_id, entity_id, account_id, item_key, side, currency,
                                balance_minor, functional_balance_minor, original_minor, party_id, opened_on,
                                last_movement_on, posting_count, created_at)
                            values (:id, :t, :e, :account, :key, :side, 'EGP', :amount, :amount, :amount, :party,
                                :opened, :opened, 1, :at)
                            """)
                    .param("id", id).param("t", tenant).param("e", entity)
                    .param("account", accounts.get(item.accountCode()))
                    .param("key", item.itemKey()).param("side", item.balanceMinor() > 0 ? "DEBIT" : "CREDIT")
                    .param("amount", item.balanceMinor()).param("party", parties.get(item.providerCode()))
                    .param("opened", item.openedOn()).param("at", Timestamp.from(AT))
                    .update();
            items.put(item.itemKey(), id);
            if (!item.statementRef().startsWith("SWF-2026-09")) {
                String key = item.providerCode() + ":" + item.statementRef();
                LocalDate[] period = periods.getOrDefault(key,
                        new LocalDate[] {item.openedOn().minusDays(3), item.openedOn()});
                UUID statement = remittanceStatement(tenant, entity, uploader, parties.get(item.providerCode()), key,
                        item.statementRef(), item.openedOn(), item.balanceMinor());
                owner().sql("update intake.statement set period_start = :from, period_end = :to where id = :id")
                        .param("from", period[0]).param("to", period[1]).param("id", statement).update();
            }
        }
        // go-live OPENING_ITEMS with the two bank balances (generator.md 7.4)
        UUID opening = statement(tenant, entity, uploader, "OPENING_ITEMS", null, "GOLIVE-ITEMS",
                "OPENING_ITEMS:GOLIVE-ITEMS", LocalDate.of(2026, 10, 31), LocalDate.of(2026, 10, 31), null, null,
                null, "POSTED", 1, 0);
        int lineNo = 1;
        for (GeneratedWorld.BankBalanceItem b : TourWorld.world().goLive().bankBalances()) {
            line(tenant, entity, opening, lineNo++, "BANK_BALANCE", b.balanceDate(), null, b.moneyAccountCode(),
                    b.balanceMinor(), b.bankName(), "{}");
        }
        return new World(tenant, entity, uploader, accounts, items, parties);
    }

    static UUID account(UUID tenant, UUID entity, String code, String systemKey, String name, String type,
            String normalSide, boolean control) {
        UUID id = Ids.newId();
        owner().sql("""
                        insert into ledger.account (id, tenant_id, entity_id, code, system_key, name_en, name_ar, type,
                            normal_side, is_control, created_at)
                        values (:id, :t, :e, :code, :key, :name, :name, :type, :side, :control, :at)
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("code", code).param("key", systemKey)
                .param("name", name).param("type", type).param("side", normalSide).param("control", control)
                .param("at", Timestamp.from(AT))
                .update();
        return id;
    }

    static UUID remittanceStatement(UUID tenant, UUID entity, UUID uploader, UUID provider, String key, String ref,
            LocalDate date, long net) {
        return statement(tenant, entity, uploader, "REMITTANCE", provider, ref, key, date.minusDays(3), date, null,
                null, null, "POSTED", 0, net);
    }

    /** The generator's BANK statement as intake publishes it; returns the statement id. */
    static UUID bankStatement(World world, String moneyAccountCode, long openingOverride, boolean mt940) {
        return bankStatement(world, TourWorld.bank(moneyAccountCode), openingOverride, mt940);
    }

    static UUID bankStatement(World world, GeneratedWorld.BankStatement s, long openingOverride, boolean mt940) {
        String moneyAccountCode = s.moneyAccountCode();
        long opening = openingOverride == Long.MIN_VALUE ? s.openingMinor() : openingOverride;
        long closing = opening + (s.closingMinor() - s.openingMinor());
        UUID bank = world.parties().get(moneyAccountCode.substring(0, 3));
        UUID id = statement(world.tenant(), world.entity(), world.uploader(), "BANK", bank, s.statementRef(),
                moneyAccountCode.substring(0, 3) + ":" + s.statementRef(), s.periodStart(), s.periodEnd(),
                s.accountNumber(), opening, closing, "PUBLISHED", s.lines().size(), closing - opening);
        for (GeneratedWorld.BankLine l : s.lines()) {
            String reference = mt940 ? l.reference() : null;
            String payload = "{\"bookingDate\": \"" + l.bookingDate() + "\", \"valueDate\": \"" + l.valueDate()
                    + "\", \"transactionCode\": " + (mt940 ? (l.amountMinor() < 0 ? "\"NCHG\"" : "\"NTRF\"") : "null")
                    + ", \"bankReference\": " + (mt940 ? "\"BR" + l.lineNo() + "\"" : "null")
                    + ", \"balanceAfterMinor\": " + l.balanceAfterMinor() + "}";
            line(world.tenant(), world.entity(), id, l.lineNo(), l.amountMinor() < 0 ? "DEBIT" : "CREDIT",
                    l.bookingDate(), l.valueDate(), reference, l.amountMinor(), l.narration(), payload);
        }
        return id;
    }

    static UUID statement(UUID tenant, UUID entity, UUID uploader, String kind, UUID counterparty, String ref,
            String key, LocalDate from, LocalDate to, String accountRef, Long opening, Long closing, String state,
            int lineCount, long net) {
        UUID document = Ids.newId();
        byte[] content = (kind + ":" + key + ":" + document).getBytes(StandardCharsets.UTF_8);
        byte[] sha = sha256(content);
        owner().sql("insert into document_blob (sha256, bytes, size_bytes) values (:sha, :bytes, :size) "
                        + "on conflict do nothing")
                .param("sha", sha).param("bytes", content).param("size", content.length).update();
        owner().sql("""
                        insert into document (id, tenant_id, entity_id, kind, subject_type, file_name, content_type,
                                              size_bytes, sha256, created_by)
                        values (:id, :t, :e, 'UPLOAD', 'intake.import_file', :name, 'text/csv', :size, :sha, :user)
                        """)
                .param("id", document).param("t", tenant).param("e", entity).param("name", key + ".csv")
                .param("size", content.length).param("sha", sha).param("user", uploader).update();
        UUID file = Ids.newId();
        owner().sql("""
                        insert into intake.import_file (id, tenant_id, entity_id, file_name, content_type, size_bytes,
                            sha256, document_id, kind, counterparty_party_id, state, uploaded_by, uploaded_at,
                            state_changed_at)
                        values (:id, :t, :e, :name, 'text/csv', :size, :sha, :document, :kind, :party, 'UPLOADED',
                                :user, :at, :at)
                        """)
                .param("id", file).param("t", tenant).param("e", entity).param("name", key + ".csv")
                .param("size", content.length).param("sha", sha).param("document", document).param("kind", kind)
                .param("party", counterparty).param("user", uploader).param("at", Timestamp.from(AT)).update();
        UUID id = Ids.newId();
        owner().sql("""
                        insert into intake.statement (id, tenant_id, entity_id, import_file_id, kind,
                            counterparty_party_id, statement_ref, statement_key, period_start, period_end,
                            statement_date, account_ref, revision, state, oracle_method, currency,
                            opening_balance_minor, closing_balance_minor, computed_net_minor, line_count, lines_hash,
                            published_at, state_changed_at, created_at)
                        values (:id, :t, :e, :file, :kind, :party, :ref, :key, :from, :to, :to, :accountRef, 1, :state,
                                'ROW_IDENTITY', 'EGP', :opening, :closing, :net, :lines, :hash, :at, :at, :at)
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("file", file).param("kind", kind)
                .param("party", counterparty).param("ref", ref).param("key", key).param("from", from)
                .param("to", to).param("accountRef", accountRef).param("state", state).param("opening", opening)
                .param("closing", closing).param("net", net).param("lines", lineCount)
                .param("hash", HexFormat.of().formatHex(sha256(id.toString().getBytes(StandardCharsets.UTF_8))))
                .param("at", Timestamp.from(AT)).update();
        return id;
    }

    static UUID line(UUID tenant, UUID entity, UUID statement, int lineNo, String type, LocalDate txnDate,
            LocalDate valueDate, String reference, long amount, String description, String payload) {
        UUID id = Ids.newId();
        owner().sql("""
                        insert into intake.statement_line (id, tenant_id, entity_id, statement_id, line_no, line_type,
                            line_key, line_hash, source_row, txn_date, value_date, reference, reference_normalized,
                            amount_minor, currency, description, description_normalized, payload, created_at)
                        values (:id, :t, :e, :statement, :lineNo, :type, :key, :hash, :lineNo, :txn, :value, :ref,
                                :refNorm, :amount, 'EGP', :description, :descriptionNorm, cast(:payload as jsonb), :at)
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("statement", statement)
                .param("lineNo", lineNo).param("type", type).param("key", "L" + lineNo)
                .param("hash", HexFormat.of().formatHex(sha256(id.toString().getBytes(StandardCharsets.UTF_8))))
                .param("txn", txnDate).param("value", valueDate).param("ref", reference)
                .param("refNorm", reference == null ? null : ArabicText.normalizeForMatch(reference))
                .param("amount", amount).param("description", description)
                .param("descriptionNorm", description == null ? null : ArabicText.normalizeForMatch(description))
                .param("payload", payload).param("at", Timestamp.from(AT))
                .update();
        return id;
    }

    /** Marks a business event POSTED, as the posting worker would (no posting rules run in these tests). */
    static void markPosted(UUID tenant, String eventKey) {
        owner().sql("""
                        update ledger.business_event set status = 'POSTED', posted_at = :at
                        where tenant_id = :t and event_key = :key
                        """)
                .param("at", Timestamp.from(AT)).param("t", tenant).param("key", eventKey).update();
    }

    static List<String> jobs(UUID tenant, String type) {
        return new ArrayList<>(owner().sql("""
                        select payload::text from work_item where tenant_id = :t and type = :type order by created_at, id
                        """)
                .param("t", tenant).param("type", type).query(String.class).list());
    }

    static byte[] sha256(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
