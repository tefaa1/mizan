package app.mizan.settlement.web;

import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.PageResponse;
import app.mizan.platform.web.Problems;
import app.mizan.settlement.ContractVersion;
import app.mizan.settlement.NewContractVersion;
import app.mizan.settlement.ProviderContracts;
import app.mizan.settlement.internal.SettlementQueries;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Providers and their effective-dated contracts (SPEC 5.5, screen 10 Providers and contracts). Everything is scoped to
 * the request's legal entity; the behaviour is specified in {@code docs/spec/settlement.md} section 7.
 */
@RestController
@Tag(name = "Settlement", description = "Providers, contracts and the line-by-line settlement of remittance statements")
public class ProvidersController {

    private final SettlementQueries queries;
    private final ProviderContracts contracts;
    private final EntityContext entityContext;
    private final AppClock clock;

    ProvidersController(SettlementQueries queries, ProviderContracts contracts, EntityContext entityContext,
            AppClock clock) {
        this.queries = queries;
        this.contracts = contracts;
        this.entityContext = entityContext;
        this.clock = clock;
    }

    @GetMapping("/api/providers")
    @PreAuthorize(SettlementPermissions.HAS_SETTLEMENT_READ)
    @Operation(summary = "List the providers of the current entity (page is zero-based)",
            description = "Parties of kind PROVIDER with the contract version in force on the business date, a "
                    + "future-dated version if one waits, and the remittance lag (settlement.v_provider_lag), "
                    + "ordered by provider code.")
    public PageResponse<ProviderSummary> listProviders(
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "50") @Min(1) @Max(200) int size) {
        return queries.providers(entityContext.requireEntityId(), clock.today(), page, size);
    }

    @GetMapping("/api/providers/{id}/contract")
    @PreAuthorize(SettlementPermissions.HAS_SETTLEMENT_READ)
    @Operation(summary = "Get a provider's contract with its terms and rate card",
            description = "The version in force on the business date, or the given version. ETag: \"<latest "
                    + "version>\", the If-Match token of PUT. 404 not_found when the provider has no such version.")
    public ResponseEntity<ProviderContractResponse> getContract(
            @PathVariable("id") UUID id,
            @RequestParam(name = "version", required = false) @Min(1) Integer version) {
        ProviderContractResponse body = queries.contract(entityContext.requireEntityId(), id, version, clock.today());
        return ResponseEntity.ok().eTag(Problems.etag(body.latestVersion())).body(body);
    }

    @PutMapping("/api/providers/{id}/contract")
    @PreAuthorize(SettlementPermissions.HAS_CONTRACTS_MANAGE)
    @Operation(summary = "Create the next effective-dated version of a provider's contract (If-Match)",
            description = "If-Match: \"<latest version>\" (\"0\" for a provider without a contract); 428 "
                    + "if_match_required without it, 412 stale_version on a mismatch. Versions after the first start "
                    + "on or after the business date (422 contract_retroactive); cross-member rules answer 422 "
                    + "contract_invalid; 409 contract_kind_changed when the kind or currency differs. Responds 201 "
                    + "with the new version and its ETag; audited as settlement.contract_version_created.")
    public ResponseEntity<ProviderContractResponse> createContractVersion(
            @PathVariable("id") UUID id,
            @Parameter(in = ParameterIn.HEADER, name = HttpHeaders.IF_MATCH, required = true,
                    description = "\"<latest version>\", \"0\" for a first version")
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody ContractVersionRequest request) {
        int expected = Problems.ifMatchVersion(ifMatch);
        UUID entity = entityContext.requireEntityId();
        ContractVersion created = contracts.createVersion(new NewContractVersion(entity, id, request.kind(),
                request.effectiveFrom(), request.calendarId(), request.terms(), expected, request.reason()));
        ProviderContractResponse body = queries.created(created, clock.today());
        return ResponseEntity.created(URI.create("/api/providers/" + id + "/contract?version=" + created.version()))
                .eTag(Problems.etag(created.version()))
                .body(body);
    }
}
