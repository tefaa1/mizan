package app.mizan.ledger.internal;

import app.mizan.ledger.AccountType;
import app.mizan.ledger.JournalComposer;
import app.mizan.ledger.Side;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The chart of accounts of one entity, loaded once per posting batch (a few dozen rows). */
final class Chart {

    /** One account. */
    record Account(UUID id, String code, String systemKey, AccountType type, Side normalSide, boolean control,
            boolean postable, boolean active, String currency) {
    }

    private final Map<UUID, Account> byId = new HashMap<>();
    private final Map<String, Account> byCode = new HashMap<>();
    private final Map<String, Account> bySystemKey = new HashMap<>();

    Chart(List<Account> accounts) {
        for (Account a : accounts) {
            byId.put(a.id(), a);
            byCode.put(a.code(), a);
            if (a.systemKey() != null) {
                bySystemKey.put(a.systemKey(), a);
            }
        }
    }

    static Chart load(JdbcClient jdbc, UUID entityId) {
        return new Chart(jdbc.sql("""
                        select id, code, system_key, type, normal_side, is_control, is_postable, is_active, currency
                        from ledger.account where entity_id = :entity
                        """)
                .param("entity", entityId)
                .query((rs, n) -> new Account(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getString("system_key"), AccountType.valueOf(rs.getString("type")),
                        Side.valueOf(rs.getString("normal_side")), rs.getBoolean("is_control"),
                        rs.getBoolean("is_postable"), rs.getBoolean("is_active"), rs.getString("currency")))
                .list());
    }

    Account bySystemKey(String key) {
        return bySystemKey.get(key);
    }

    Account byCode(String code) {
        return byCode.get(code);
    }

    Account byId(UUID id) {
        return byId.get(id);
    }

    /** Resolves a rule's account reference. */
    Account resolve(JournalComposer.AccountRef ref) {
        Account account = switch (ref) {
            case JournalComposer.BySystemKey k -> bySystemKey.get(k.systemKey());
            case JournalComposer.ByCode c -> byCode.get(c.code());
            case JournalComposer.ById i -> byId.get(i.accountId());
        };
        if (account == null) {
            throw new PostingException("account_not_found", "no account " + describe(ref) + " in the entity's chart");
        }
        return account;
    }

    static String describe(JournalComposer.AccountRef ref) {
        return switch (ref) {
            case JournalComposer.BySystemKey k -> "with system key " + k.systemKey();
            case JournalComposer.ByCode c -> "with code " + c.code();
            case JournalComposer.ById i -> i.accountId().toString();
        };
    }
}
