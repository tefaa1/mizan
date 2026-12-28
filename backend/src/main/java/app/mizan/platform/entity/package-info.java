/**
 * Legal entities: {@link app.mizan.platform.entity.LegalEntities}, the current entity of a request
 * ({@link app.mizan.platform.entity.EntityContext}, header {@code X-Mizan-Entity}), entity modes and the
 * {@link app.mizan.platform.entity.RequiresMode} module flag.
 *
 * <p>Exposed to the other application modules as the named interface {@code platform-entity}.
 */
@NamedInterface("platform-entity")
package app.mizan.platform.entity;

import org.springframework.modulith.NamedInterface;
