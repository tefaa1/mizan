package app.mizan.commerce.web;

import app.mizan.commerce.MoneyState;
import app.mizan.commerce.ShipmentKind;
import app.mizan.commerce.ShipmentStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/** A shipment as a list cell: enough to show the AWB and both states. */
public record ShipmentRef(
        @NotNull UUID id,
        @NotBlank String awb,
        @NotNull ShipmentKind kind,
        @NotNull ShipmentStatus status,
        @NotNull MoneyState moneyState) {
}
