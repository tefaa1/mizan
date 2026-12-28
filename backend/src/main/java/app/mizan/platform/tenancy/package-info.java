/**
 * Tenancy: {@link app.mizan.platform.tenancy.TenantContext} binds the tenant of the current execution and
 * {@link app.mizan.platform.tenancy.EntityScope} the legal entities it may see, its
 * {@link app.mizan.platform.tenancy.PrincipalKind} and, for portal sessions, the portal user's party and user; the
 * tenant-aware transaction manager copies them into {@code app.tenant_id}, {@code app.entity_ids},
 * {@code app.principal_kind}, {@code app.party_id} and {@code app.user_id}, by which Row Level Security filters every
 * tenant-scoped, entity-owned and portal-fenced table (ADR-013).
 *
 * <p>Exposed to the other application modules as the named interface {@code platform-tenancy}.
 */
@NamedInterface("platform-tenancy")
package app.mizan.platform.tenancy;

import org.springframework.modulith.NamedInterface;
