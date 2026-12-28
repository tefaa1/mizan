/**
 * Web conventions: RFC 9457 problem responses with a stable {@code code},
 * {@link app.mizan.platform.web.DomainException} for business rule violations,
 * {@link app.mizan.platform.web.SqlStateProblems} for the database's invariants (MZ001..MZ009),
 * {@link app.mizan.platform.web.PageResponse} and {@link app.mizan.platform.web.CursorPage} for lists, and the
 * {@link app.mizan.platform.web.Idempotent} marker for commands from outside input.
 *
 * <p>Exposed to the other application modules as the named interface {@code platform-web}.
 */
@NamedInterface("platform-web")
package app.mizan.platform.web;

import org.springframework.modulith.NamedInterface;
