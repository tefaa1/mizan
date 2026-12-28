package app.mizan.platform.users;

import app.mizan.platform.web.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Screen 24, users and role grants: the admin grants and revokes, the owner approves money-permission grants. */
@RestController
@Tag(name = "Users", description = "Users and role grants")
class UsersController {

    private final RoleGrantService grants;

    UsersController(RoleGrantService grants) {
        this.grants = grants;
    }

    @GetMapping("/api/users")
    @PreAuthorize("hasAnyAuthority('admin:users', 'grants:approve')")
    @Operation(summary = "List the users with their active and pending role grants")
    public PageResponse<UserDto> users() {
        List<UserDto> users = grants.users();
        return PageResponse.of(users, 0, Math.max(1, users.size()), users.size());
    }

    @PostMapping("/api/role-grants")
    @PreAuthorize("hasAuthority('admin:users')")
    @Operation(summary = "Grant a role",
            description = "A role with an approval or money permission is granted PENDING and needs the owner's "
                    + "approval (a ROLE_GRANT approval request); other roles are ACTIVE at once. Granting a role to "
                    + "oneself answers 409 segregation_of_duties (rule no_self_grant).")
    public ResponseEntity<RoleGrantDto> grant(@Valid @RequestBody NewRoleGrant request) {
        RoleGrantDto grant = grants.grant(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(grant);
    }

    @PostMapping("/api/role-grants/{id}/revoke")
    @PreAuthorize("hasAuthority('admin:users')")
    @Operation(summary = "Revoke an active or pending role grant",
            description = "Ends the grantee's sessions; a pending grant's approval request is cancelled.")
    public RoleGrantDto revoke(@PathVariable("id") UUID id,
            @Valid @RequestBody(required = false) RevokeRoleGrant request) {
        return grants.revoke(id, request == null ? null : request.reason());
    }
}
