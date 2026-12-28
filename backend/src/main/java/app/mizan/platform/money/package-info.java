/**
 * Money: {@link app.mizan.platform.money.Money} ({@code long} minor units plus an ISO 4217 code),
 * {@link app.mizan.platform.money.Currencies} (supported codes and minor units) and
 * {@link app.mizan.platform.money.Allocation} (largest-remainder splits that never lose a minor unit).
 *
 * <p>Exposed to the other application modules as the named interface {@code platform-money}.
 */
@NamedInterface("platform-money")
package app.mizan.platform.money;

import org.springframework.modulith.NamedInterface;
