package app.mizan.banking.internal;

import app.mizan.banking.MatchActorKind;
import app.mizan.banking.MatchGroupState;
import app.mizan.banking.MatchGroupView;
import app.mizan.banking.MatchItemView;
import app.mizan.banking.MatchSide;
import app.mizan.banking.MatchStrategyKind;
import app.mizan.banking.matching.Signatures;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads and writes match groups and their members (docs/spec/banking.md 3.3, 3.5, 7.4). */
@Component
class MatchGroupStore {

    static final String COLUMNS = """
            g.id, g.entity_id, g.money_account_id, g.state, g.actor_kind, g.strategy, g.rule_version, g.ambiguous,
            g.search_complete, g.currency, g.amount_minor, g.allocated_minor, g.difference_minor,
            g.difference_account_key, g.tolerance_minor, g.value_date, g.alternatives::text as alternatives,
            g.evidence::text as evidence, g.note, g.proposed_by, g.proposed_at, g.approval_request_id, g.approved_by,
            g.approved_at, g.rejected_by, g.rejected_at, g.rejection_reason, g.reversed_by, g.reversed_at,
            g.reversal_reason, g.claimed_by, g.claim_expires_at, g.version, g.signature""";

    /** One open-item allocation of a new group. */
    record Allocation(String accountKey, String openItemKey, UUID openItemId, UUID partyId, long amountMinor) {
    }

    /** A group to insert with its lines (id and full amount) and allocations. */
    record NewGroup(UUID entityId, UUID moneyAccountId, MatchActorKind actorKind, MatchStrategyKind strategy,
            String ruleVersion, boolean ambiguous, boolean searchComplete, JsonNode alternatives, String currency,
            long toleranceMinor, LocalDate valueDate, JsonNode evidence, String note, UUID proposedBy,
            Instant proposedAt, List<BankLineRow> lines, List<Allocation> allocations) {

        long amountMinor() {
            return lines.stream().mapToLong(BankLineRow::amountMinor).sum();
        }

        long allocatedMinor() {
            return allocations.stream().mapToLong(Allocation::amountMinor).sum();
        }

        String signature() {
            return Signatures.of(lines.stream().map(BankLineRow::id).toList(), allocations.stream()
                    .map(a -> new Signatures.Member(a.accountKey(), a.openItemKey(), a.amountMinor())).toList());
        }
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    MatchGroupStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Inserts the group and its members and moves its lines to PROPOSED (lines must be UNMATCHED, or PROPOSED in
     * {@code resolvedGroupId}). Returns the id.
     */
    UUID insert(NewGroup g, UUID resolvedGroupId) {
        UUID id = Ids.newId();
        UUID tenantId = TenantContext.require();
        long amount = g.amountMinor();
        long allocated = g.allocatedMinor();
        long difference = amount - allocated;
        String differenceKey = difference < 0 ? "BANK_CHARGES" : difference > 0 ? "SUSPENSE" : null;
        jdbc.sql("""
                        insert into banking.match_group (id, tenant_id, entity_id, money_account_id, state, actor_kind,
                            strategy, rule_version, ambiguous, search_complete, alternatives, currency, amount_minor,
                            allocated_minor, difference_minor, difference_account_key, tolerance_minor, value_date,
                            evidence, signature, note, proposed_by, proposed_at, created_at)
                        values (:id, :tenant, :entity, :account, 'PROPOSED', :actor, :strategy, :ruleVersion, :ambiguous,
                            :complete, cast(:alternatives as jsonb), :currency, :amount, :allocated, :difference,
                            :differenceKey, :tolerance, :valueDate, cast(:evidence as jsonb), :signature, :note,
                            :proposedBy, :proposedAt, :proposedAt)
                        """)
                .param("id", id)
                .param("tenant", tenantId)
                .param("entity", g.entityId())
                .param("account", g.moneyAccountId())
                .param("actor", g.actorKind().name())
                .param("strategy", g.strategy().name())
                .param("ruleVersion", g.ruleVersion())
                .param("ambiguous", g.ambiguous())
                .param("complete", g.searchComplete())
                .param("alternatives", g.alternatives() == null ? "[]" : json.writeValueAsString(g.alternatives()))
                .param("currency", g.currency())
                .param("amount", amount)
                .param("allocated", allocated)
                .param("difference", difference)
                .param("differenceKey", differenceKey)
                .param("tolerance", g.toleranceMinor())
                .param("valueDate", g.valueDate())
                .param("evidence", g.evidence() == null ? "{}" : json.writeValueAsString(g.evidence()))
                .param("signature", g.signature())
                .param("note", g.note())
                .param("proposedBy", g.proposedBy())
                .param("proposedAt", Sql.ts(g.proposedAt()))
                .update();
        for (BankLineRow line : g.lines()) {
            jdbc.sql("""
                            insert into banking.match_item (id, tenant_id, entity_id, match_group_id, side, bank_line_id,
                                amount_minor, created_at)
                            values (:id, :tenant, :entity, :group, 'BANK_LINE', :line, :amount, :now)
                            """)
                    .param("id", Ids.newId()).param("tenant", tenantId).param("entity", g.entityId())
                    .param("group", id).param("line", line.id()).param("amount", line.amountMinor())
                    .param("now", Sql.ts(g.proposedAt()))
                    .update();
        }
        for (Allocation a : g.allocations()) {
            jdbc.sql("""
                            insert into banking.match_item (id, tenant_id, entity_id, match_group_id, side, open_item_key,
                                open_item_id, account_key, party_id, amount_minor, created_at)
                            values (:id, :tenant, :entity, :group, 'OPEN_ITEM', :key, :itemId, :accountKey, :party,
                                :amount, :now)
                            """)
                    .param("id", Ids.newId()).param("tenant", tenantId).param("entity", g.entityId())
                    .param("group", id).param("key", a.openItemKey()).param("itemId", a.openItemId())
                    .param("accountKey", a.accountKey()).param("party", a.partyId()).param("amount", a.amountMinor())
                    .param("now", Sql.ts(g.proposedAt()))
                    .update();
        }
        int moved = jdbc.sql("""
                        update banking.bank_line
                        set state = 'PROPOSED', match_group_id = :group, version = version + 1
                        where id = any(cast(:ids as uuid[]))
                          and (state = 'UNMATCHED'
                               or (state = 'PROPOSED' and match_group_id = cast(:resolved as uuid)))
                        """)
                .param("group", id)
                .param("ids", Sql.uuidArray(g.lines().stream().map(BankLineRow::id).toList()))
                .param("resolved", resolvedGroupId)
                .update();
        if (moved != g.lines().size()) {
            throw new IllegalStateException("Match group " + id + " could not take all of its lines");
        }
        return id;
    }

    Optional<MatchGroupView> find(UUID id) {
        return jdbc.sql("select " + COLUMNS + " from banking.match_group g where g.id = :id")
                .param("id", id)
                .query(this::map)
                .optional()
                .map(this::withItems);
    }

    /** The group locked FOR UPDATE, with its members. */
    Optional<MatchGroupView> lock(UUID id) {
        return jdbc.sql("select " + COLUMNS + " from banking.match_group g where g.id = :id for update")
                .param("id", id)
                .query(this::map)
                .optional()
                .map(this::withItems);
    }

    MatchGroupView withItems(MatchGroupView g) {
        List<MatchItemView> items = jdbc.sql("""
                        select i.id, i.side, i.bank_line_id, i.account_key, i.open_item_key, i.open_item_id, i.party_id,
                               i.amount_minor, l.line_no
                        from banking.match_item i
                        left join banking.bank_line l on l.id = i.bank_line_id
                        where i.match_group_id = :g
                        order by i.side, l.line_no nulls last, i.open_item_key, i.id
                        """)
                .param("g", g.id())
                .query((rs, n) -> new MatchItemView(rs.getObject("id", UUID.class),
                        MatchSide.valueOf(rs.getString("side")), rs.getObject("bank_line_id", UUID.class),
                        rs.getString("account_key"), rs.getString("open_item_key"),
                        rs.getObject("open_item_id", UUID.class), rs.getObject("party_id", UUID.class),
                        rs.getLong("amount_minor")))
                .list();
        return new MatchGroupView(g.id(), g.entityId(), g.moneyAccountId(), g.state(), g.actorKind(), g.strategy(),
                g.ruleVersion(), g.ambiguous(), g.searchComplete(), g.currency(), g.amountMinor(), g.allocatedMinor(),
                g.differenceMinor(), g.differenceAccountKey(), g.toleranceMinor(), g.valueDate(), items,
                g.alternatives(), g.evidence(), g.note(), g.proposedBy(), g.proposedAt(), g.approvalRequestId(),
                g.approvedBy(), g.approvedAt(), g.rejectedBy(), g.rejectedAt(), g.rejectionReason(), g.reversedBy(),
                g.reversedAt(), g.reversalReason(), g.claimedBy(), g.claimExpiresAt(), g.version());
    }

    MatchGroupView map(ResultSet rs, int row) throws SQLException {
        return new MatchGroupView(
                rs.getObject("id", UUID.class),
                rs.getObject("entity_id", UUID.class),
                rs.getObject("money_account_id", UUID.class),
                MatchGroupState.valueOf(rs.getString("state")),
                MatchActorKind.valueOf(rs.getString("actor_kind")),
                MatchStrategyKind.valueOf(rs.getString("strategy")),
                rs.getString("rule_version"),
                rs.getBoolean("ambiguous"),
                rs.getBoolean("search_complete"),
                rs.getString("currency").trim(),
                rs.getLong("amount_minor"),
                rs.getLong("allocated_minor"),
                rs.getLong("difference_minor"),
                rs.getString("difference_account_key"),
                rs.getLong("tolerance_minor"),
                Sql.date(rs, "value_date"),
                List.of(),
                json.readTree(rs.getString("alternatives")),
                json.readTree(rs.getString("evidence")),
                rs.getString("note"),
                rs.getObject("proposed_by", UUID.class),
                Sql.instant(rs, "proposed_at"),
                rs.getObject("approval_request_id", UUID.class),
                rs.getObject("approved_by", UUID.class),
                Sql.instant(rs, "approved_at"),
                rs.getObject("rejected_by", UUID.class),
                Sql.instant(rs, "rejected_at"),
                rs.getString("rejection_reason"),
                rs.getObject("reversed_by", UUID.class),
                Sql.instant(rs, "reversed_at"),
                rs.getString("reversal_reason"),
                rs.getObject("claimed_by", UUID.class),
                Sql.instant(rs, "claim_expires_at"),
                rs.getInt("version"));
    }

    /** The lines of a group, by line number. */
    List<BankLineRow> lines(UUID groupId) {
        return jdbc.sql("select " + BankLineRow.COLUMNS + " from banking.bank_line l "
                        + "join banking.match_item i on i.bank_line_id = l.id and i.side = 'BANK_LINE' "
                        + "where i.match_group_id = :g order by l.line_no, l.id")
                .param("g", groupId)
                .query(BankLineRow::map)
                .list();
    }

    /**
     * Signatures of the entity's REJECTED and REVERSED groups. Groups the system took back because their candidates
     * changed do not count: nobody refused them.
     */
    java.util.Set<String> blockedSignatures(UUID entityId) {
        return new java.util.HashSet<>(jdbc.sql("""
                        select signature from banking.match_group
                        where entity_id = :e and state in ('REJECTED', 'REVERSED')
                          and coalesce(rejection_reason, '') <> 'candidates_changed'
                        """)
                .param("e", entityId).query(String.class).list());
    }
}
