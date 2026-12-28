package app.mizan.platform.security;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** {@link CurrentUser} from the session token of the current request ({@link SessionUser}). */
@Component
class SessionCurrentUser implements CurrentUser {

    @Override
    public boolean isAuthenticated() {
        return SessionUser.current().isPresent();
    }

    @Override
    public UUID userId() {
        return SessionUser.require().userId();
    }

    @Override
    public String personaKey() {
        return SessionUser.require().persona();
    }

    @Override
    public boolean has(Permission permission) {
        return SessionUser.require().hasPermission(permission);
    }

    @Override
    public Set<Role> roles() {
        Set<Role> roles = EnumSet.noneOf(Role.class);
        for (String key : SessionUser.require().roles()) {
            Role.fromKey(key).ifPresent(roles::add);
        }
        return roles;
    }

    @Override
    public List<UUID> entityIds() {
        return SessionUser.require().entityIds();
    }
}
