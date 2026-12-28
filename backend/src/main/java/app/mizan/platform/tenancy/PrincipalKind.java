package app.mizan.platform.tenancy;

import java.util.Locale;

/**
 * What kind of principal a transaction runs for. The tenant-aware transaction manager writes it to the Postgres setting
 * {@code app.principal_kind} (lower case, {@link #setting()}); {@code platform_entity_scope()} returns the empty scope
 * for any other value, so entity-owned rows stay invisible to code that bound only a tenant.
 */
public enum PrincipalKind {

    /** A back-office user's web request; its entity scope comes from the session ({@code ents} claim). */
    STAFF,

    /** Jobs, seed builders and startup work, bound to every entity of their tenant. */
    SYSTEM,

    /** A portal user (employee, supplier), R2a. */
    PORTAL;

    /** The value of {@code app.principal_kind}: {@code staff}, {@code system} or {@code portal}. */
    public String setting() {
        return name().toLowerCase(Locale.ROOT);
    }
}
