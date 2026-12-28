package app.mizan.platform.entity;

/**
 * How Mizan runs for a legal entity ({@code legal_entity.mode}). In FINANCE_OPS mode Mizan sits next to the merchant's
 * system of record and owns cash, settlement and reconciliation; in BOOKS mode it also keeps the books. Controllers
 * that only make sense in one mode carry {@link RequiresMode}.
 */
public enum EntityMode {
    FINANCE_OPS,
    BOOKS
}
