package app.mizan.platform.money;

import app.mizan.platform.audit.AuditLog;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Guarded balances (r2a 2.2 [D10]): {@code BalanceGuards.move(entityId, "CASHBOX:CASH-HO", -50000, "EGP", ref)} moves a
 * balance that must never go negative, through the {@link BalanceGuardProvider} of the key's prefix, in the caller's
 * transaction. Every move is audited {@code balanceguard.moved}. A module that moves cash never calls banking's bean.
 */
@Component
public class BalanceGuards {

    private final ObjectProvider<BalanceGuardProvider> providers;
    private final AuditLog audit;

    BalanceGuards(ObjectProvider<BalanceGuardProvider> providers, AuditLog audit) {
        this.providers = providers;
        this.audit = audit;
    }

    /** Moves the balance of {@code key}; returns the new balance. */
    public long move(UUID entityId, String key, long deltaMinor, String currency, String reference) {
        BalanceGuardProvider provider = provider(key);
        long balance = provider.move(entityId, key, deltaMinor, currency, reference);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("key", key);
        data.put("deltaMinor", deltaMinor);
        data.put("currency", currency);
        data.put("reference", reference);
        data.put("balanceMinor", balance);
        audit.recordForEntity(entityId, "balanceguard.moved", "balance_guard", key,
                "Moved " + key + " by " + deltaMinor + " " + currency + " (" + reference + ")", data);
        return balance;
    }

    public long balance(UUID entityId, String key) {
        return provider(key).balance(entityId, key);
    }

    private BalanceGuardProvider provider(String key) {
        return providers.orderedStream()
                .filter(p -> key != null && key.startsWith(p.prefix()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No balance guard handles the key " + key));
    }
}
