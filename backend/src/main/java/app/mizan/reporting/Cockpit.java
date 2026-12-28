package app.mizan.reporting;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code GET /api/cockpit}: the finance cockpit of the current entity as of the business date. Tile keys are stable
 * and kebab-case (the UI renders {@code cockpit-tile-<key>}): {@code cash-at-banks}, {@code cash-at-couriers},
 * {@code in-transit}, {@code unexplained-cod-gap}, {@code claims-expiring}, {@code pending-approvals},
 * {@code recovered-this-month}.
 *
 * @param currency the entity's functional currency
 */
public record Cockpit(UUID entityId, LocalDate asOfDate, String currency, List<CockpitTile> tiles) {

    public Cockpit {
        tiles = List.copyOf(tiles);
    }

    /** The tile with {@code key}, if any. */
    public java.util.Optional<CockpitTile> tile(String key) {
        return tiles.stream().filter(t -> t.key().equals(key)).findFirst();
    }
}
