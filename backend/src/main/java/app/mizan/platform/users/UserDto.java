package app.mizan.platform.users;

import java.util.List;
import java.util.UUID;

/** A user of the tenant with their ACTIVE and PENDING grants. */
public record UserDto(UUID id, String persona, String displayName, String title, String email, String app,
        String locale, boolean active, List<RoleGrantDto> grants) {
}
