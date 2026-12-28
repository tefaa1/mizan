/**
 * Audit trail: {@link app.mizan.platform.audit.AuditLog} appends who (a person, a rule, the AI or the system) did what
 * to which subject, per tenant and, optionally, legal entity, with the correlation id of the request or job
 * ({@link app.mizan.platform.audit.Correlation}).
 *
 * <p>Exposed to the other application modules as the named interface {@code platform-audit}.
 */
@NamedInterface("platform-audit")
package app.mizan.platform.audit;

import org.springframework.modulith.NamedInterface;
