/**
 * Time: {@link app.mizan.platform.time.AppClock} gives the business date ({@code tenant.as_of_date}), real time and the
 * entity's zone; the demo clock moves a sandbox's business date by business days and notifies every
 * {@link app.mizan.platform.time.ClockAdvanceListener}.
 *
 * <p>Exposed to the other application modules as the named interface {@code platform-time}.
 */
@NamedInterface("platform-time")
package app.mizan.platform.time;

import org.springframework.modulith.NamedInterface;
