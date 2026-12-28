/**
 * Outbox: simulated outgoing e-mail ({@link app.mizan.platform.outbox.Outbox}); nothing leaves the machine.
 *
 * <p>Exposed to the other application modules as the named interface {@code platform-outbox}.
 */
@NamedInterface("platform-outbox")
package app.mizan.platform.outbox;

import org.springframework.modulith.NamedInterface;
