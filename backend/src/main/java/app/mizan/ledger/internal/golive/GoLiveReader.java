package app.mizan.ledger.internal.golive;

import app.mizan.ledger.OpenItemKeys;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.party.Parties;
import app.mizan.platform.party.Party;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Loads {@link GoLiveData} (docs/spec/ledger.md 11.1, 11.3) from the SQL contracts of intake, banking and commerce.
 * A source view that does not exist yet ({@code to_regclass}) makes its checks non-blocking.
 */
@Component
public class GoLiveReader {

    static final List<String> KINDS = List.of("OPENING_TB", "OPENING_ITEMS");

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Parties parties;

    GoLiveReader(JdbcClient jdbc, JsonMapper json, Parties parties) {
        this.jdbc = jdbc;
        this.json = json;
        this.parties = parties;
    }

    public GoLiveData read(LegalEntity entity) {
        UUID entityId = entity.id();
        String ccy = entity.functionalCurrency();
        List<GoLiveData.File> files = exists("intake.v_statement") ? files(entityId) : List.of();
        List<GoLiveData.TbLine> tb = new ArrayList<>();
        List<GoLiveData.ItemLine> items = new ArrayList<>();
        Map<String, Optional<UUID>> partyCache = new HashMap<>();
        for (GoLiveData.File f : files) {
            jdbc.sql("""
                            select l.line_type, l.txn_date, l.reference, l.awb, l.awb_normalized, l.amount_minor,
                                   l.currency, l.payload::text as payload
                            from intake.v_statement_line l
                            where l.statement_id = :statement
                            order by l.line_no
                            """)
                    .param("statement", f.statementId())
                    .query(rs -> {
                        JsonNode p = json.readTree(rs.getString("payload"));
                        String lineType = rs.getString("line_type");
                        long amount = rs.getLong("amount_minor");
                        String currency = rs.getString("currency");
                        if ("OPENING_TB".equals(f.kind())) {
                            tb.add(new GoLiveData.TbLine(text(p, "accountCode"), text(p, "accountName"), amount,
                                    currency));
                            return;
                        }
                        String providerCode = text(p, "providerCode");
                        String reference = rs.getString("reference");
                        String awb = rs.getString("awb_normalized");
                        if (awb == null) {
                            awb = rs.getString("awb");
                        }
                        String key = text(p, "openItemKey");
                        if (key == null) {
                            key = switch (lineType) {
                                case "PENDING_COD" -> awb == null ? null : OpenItemKeys.shipment(awb);
                                case "REMITTANCE_IN_TRANSIT" -> providerCode == null || reference == null ? null
                                        : OpenItemKeys.remit(OpenItemKeys.statementKey(providerCode, reference));
                                case "PROVIDER_PAYABLE" -> providerCode == null || reference == null ? null
                                        : OpenItemKeys.providerPayable(OpenItemKeys.statementKey(providerCode,
                                                reference));
                                case "PLATFORM_WALLET", "WALLET" -> providerCode == null ? null : OpenItemKeys.wallet(providerCode);
                                default -> null;
                            };
                        }
                        UUID partyId = providerCode == null ? null
                                : partyCache.computeIfAbsent(providerCode,
                                        c -> parties.findByCode(c).map(Party::id)).orElse(null);
                        LocalDate opened = rs.getObject("txn_date", LocalDate.class);
                        String ref = reference != null ? reference
                                : text(p, "moneyAccountCode") != null ? text(p, "moneyAccountCode")
                                : text(p, "orderNumber");
                        if ("PENDING_COD".equals(lineType) && awb != null) {
                            ref = "AWB " + awb + (text(p, "orderNumber") != null ? " order " + text(p, "orderNumber")
                                    : "");
                        }
                        items.add(new GoLiveData.ItemLine(lineType, text(p, "accountCode"), key, providerCode, partyId,
                                amount, currency, ref, opened, awb, text(p, "moneyAccountCode")));
                    });
        }
        List<GoLiveData.ChartAccount> chart = jdbc.sql("""
                        select id, code, system_key, normal_side, is_control, is_postable, is_active
                        from ledger.account where entity_id = :entity order by code
                        """)
                .param("entity", entityId)
                .query((rs, n) -> new GoLiveData.ChartAccount(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getString("system_key"), rs.getString("normal_side"), rs.getBoolean("is_control"),
                        rs.getBoolean("is_postable"), rs.getBoolean("is_active")))
                .list();
        boolean banking = exists("banking.v_money_account");
        List<GoLiveData.MoneyAccount> money = banking ? moneyAccounts(entity) : List.of();
        boolean commerce = exists("commerce.v_shipment");
        List<String> unknown = new ArrayList<>();
        if (commerce) {
            List<String> awbs = items.stream().filter(i -> "PENDING_COD".equals(i.lineType()))
                    .map(GoLiveData.ItemLine::awbNormalized).filter(a -> a != null).distinct().toList();
            if (!awbs.isEmpty()) {
                unknown.addAll(jdbc.sql("""
                                select a.awb from unnest(cast(:awbs as text[])) a(awb)
                                where not exists (select 1 from commerce.v_shipment s
                                                  where s.entity_id = :entity and s.awb_normalized = a.awb)
                                order by a.awb
                                """)
                        .param("awbs", awbs.toArray(String[]::new))
                        .param("entity", entityId)
                        .query(String.class).list());
            }
        }
        return new GoLiveData(entityId, ccy, entity.cutOverDate(), files, tb, items, chart, money, banking, commerce,
                unknown);
    }

    /** The latest revision of every go-live statement key of the entity, not SUPERSEDED. */
    public List<GoLiveData.File> files(UUID entityId) {
        boolean importFiles = exists("intake.v_import_file");
        String fileJoin = importFiles
                ? "left join intake.v_import_file f on f.id = s.import_file_id"
                : "left join (select null::uuid as id, null::text as file_name, null::uuid as document_id) f on false";
        return jdbc.sql("""
                        select s.id, s.import_file_id, s.kind, f.file_name, s.statement_ref, s.revision, s.line_count,
                               f.document_id, s.published_at
                        from intake.v_statement s
                        """ + fileJoin + """

                        where s.entity_id = :entity
                          and s.kind in ('OPENING_TB', 'OPENING_ITEMS')
                          and s.state <> 'SUPERSEDED'
                          and not exists (select 1 from intake.v_statement n
                                          where n.entity_id = s.entity_id and n.statement_key = s.statement_key
                                            and n.kind = s.kind and n.revision > s.revision)
                        order by s.kind desc, s.statement_ref, s.id
                        """)
                .param("entity", entityId)
                .query((rs, n) -> new GoLiveData.File(rs.getObject("id", UUID.class),
                        rs.getObject("import_file_id", UUID.class), rs.getString("kind"), rs.getString("file_name"),
                        rs.getString("statement_ref"), rs.getInt("revision"), rs.getInt("line_count"),
                        rs.getObject("document_id", UUID.class), instant(rs.getObject("published_at",
                                OffsetDateTime.class))))
                .list();
    }

    private List<GoLiveData.MoneyAccount> moneyAccounts(LegalEntity entity) {
        boolean statements = exists("intake.v_statement");
        boolean lines = exists("banking.v_bank_line");
        String opening = statements && lines && entity.cutOverDate() != null ? """
                (select s.opening_balance_minor from intake.v_statement s
                 where s.entity_id = m.entity_id and s.kind = 'BANK' and s.state <> 'SUPERSEDED'
                   and s.period_start >= :cutOver
                   and (s.account_ref = m.account_ref
                        or exists (select 1 from banking.v_bank_line l
                                   where l.statement_id = s.id and l.money_account_id = m.id))
                 order by s.period_start, s.revision desc limit 1)
                """ : "cast(null as bigint)";
        JdbcClient.StatementSpec spec = jdbc.sql("select m.code, m.ledger_account_id, " + opening
                        + " as first_opening from banking.v_money_account m where m.entity_id = :entity order by m.code")
                .param("entity", entity.id());
        if (opening.contains(":cutOver")) {
            spec = spec.param("cutOver", entity.cutOverDate());
        }
        return spec.query((rs, n) -> new GoLiveData.MoneyAccount(rs.getString("code"),
                        rs.getObject("ledger_account_id", UUID.class), (Long) rs.getObject("first_opening")))
                .list();
    }

    private boolean exists(String relation) {
        return Boolean.TRUE.equals(jdbc.sql("select to_regclass(:name) is not null")
                .param("name", relation).query(Boolean.class).single());
    }

    private static String text(JsonNode node, String member) {
        JsonNode v = node.get(member);
        if (v == null || v.isNull()) {
            return null;
        }
        String s = v.asString();
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static java.time.Instant instant(OffsetDateTime t) {
        return t == null ? null : t.toInstant();
    }
}
