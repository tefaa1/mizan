package app.mizan.platform.settings;

import app.mizan.platform.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Settings screen (23): the current entity, its calendar and approval matrix; holidays and display settings. */
@RestController
@Tag(name = "Settings", description = "Legal entity settings, calendar and approval matrix")
class EntitySettingsController {

    private final EntitySettingsService settings;

    EntitySettingsController(EntitySettingsService settings) {
        this.settings = settings;
    }

    @GetMapping("/api/entities/current")
    @Operation(summary = "The current entity with its business calendar, business date and approval matrix",
            description = "The entity of the X-Mizan-Entity header, else the tenant's primary entity. ETag: the "
                    + "entity's version.")
    public ResponseEntity<CurrentEntityDto> current() {
        CurrentEntityDto current = settings.current();
        return ResponseEntity.ok().eTag(Problems.etag(current.entity().version())).body(current);
    }

    @PutMapping("/api/entities/{id}/settings")
    @PreAuthorize("hasAuthority('admin:settings')")
    @Operation(summary = "Update future holidays and display settings (If-Match: the entity's version)",
            description = "Holidays on or before the business date cannot change (422 holiday_in_past). 412 "
                    + "stale_version when the entity changed meanwhile, 428 if_match_required without If-Match.")
    public ResponseEntity<CurrentEntityDto> update(@PathVariable("id") UUID id,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody EntitySettingsUpdate update) {
        int expected = Problems.ifMatchVersion(ifMatch);
        CurrentEntityDto updated = settings.update(id, expected, update);
        return ResponseEntity.ok().eTag(Problems.etag(updated.entity().version())).body(updated);
    }
}
