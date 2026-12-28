package app.mizan.platform.time;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * Time as Mizan's modules see it (SPEC 2.2).
 *
 * <ul>
 *   <li>{@link #today()}: the business date of the bound tenant ({@code tenant.as_of_date}). Every business date
 *       (document dates, deadlines, aging, due dates) derives from it; SQL receives it as the bind parameter
 *       {@code :today}, never {@code current_date}. In a demo sandbox it moves only through the demo clock
 *       ({@code POST /api/demo/clock/advance}).</li>
 *   <li>{@link #instant()}: real wall-clock time (UTC) for records of what happened when: {@code created_at}, the
 *       audit trail, queue timing, sessions.</li>
 *   <li>{@link #zone()}: the time zone of the tenant's primary legal entity (the default zone when it has none).</li>
 * </ul>
 */
public interface AppClock {

    /**
     * The business date of the tenant bound in {@code TenantContext}.
     *
     * @throws app.mizan.platform.tenancy.TenantNotBoundException when no tenant is bound
     */
    LocalDate today();

    /** Real time, never shifted. */
    Instant instant();

    /** The time zone business dates are kept in. */
    ZoneId zone();
}
