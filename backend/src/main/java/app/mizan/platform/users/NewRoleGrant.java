package app.mizan.platform.users;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code POST /api/role-grants}. R2a: {@code delegateOfUserId} + {@code note} make a time-boxed delegation (at most 31
 * days, {@code amountCapMinor} applies to every money command it authorizes); in prod auth mode {@code email},
 * {@code displayName}, {@code app} (and {@code partyId} for portal users) without {@code userId} invite a new user.
 */
public record NewRoleGrant(
        UUID userId,
        @NotBlank @Size(max = 64) String role,
        @Size(max = 50) List<UUID> entityIds,
        LocalDate validFrom,
        LocalDate validTo,
        @PositiveOrZero Long amountCapMinor,
        UUID delegateOfUserId,
        @Size(max = 500) String note,
        @Size(max = 200) String email,
        @Size(max = 120) String displayName,
        String app,
        UUID partyId) {
}
