package app.mizan.ai.web;

import app.mizan.ai.AiUseCase;
import app.mizan.ai.ConditionalOnAiEnabled;
import app.mizan.ai.web.AiDtos.AiCallsResponse;
import app.mizan.ai.web.AiDtos.AiSettingsRequest;
import app.mizan.platform.ai.AiStatus;
import app.mizan.platform.ai.AiStatusProvider;
import app.mizan.platform.ai.TenantAiSwitch;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.DomainException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The AI switch of the workspace and the metered calls with their traces. No route exists under {@code off}. */
@RestController
@ConditionalOnAiEnabled
@Tag(name = "AI", description = "Optional AI features: the workspace switch, metered calls and traces")
public class AiController {

    private final TenantAiSwitch tenantSwitch;
    private final AiStatusProvider status;
    private final AuditLog audit;
    private final AiCallQueries queries;
    private final TransactionTemplate transactions;

    AiController(TenantAiSwitch tenantSwitch, AiStatusProvider status, AuditLog audit, AiCallQueries queries,
            PlatformTransactionManager transactions) {
        this.tenantSwitch = tenantSwitch;
        this.status = status;
        this.audit = audit;
        this.queries = queries;
        this.transactions = new TransactionTemplate(transactions);
    }

    @PutMapping("/api/ai/settings")
    @PreAuthorize("hasAuthority('admin:settings')")
    @Operation(summary = "Switch AI on or off for the workspace",
            description = "Audited as ai.tenant_switch_changed. Answers the signed-in body of GET /api/meta/ai. With "
                    + "the switch off, the AI actions answer 409 ai-disabled and the manual paths stay.")
    public AiStatus settings(@Valid @RequestBody AiSettingsRequest request) {
        UUID tenantId = TenantContext.require();
        transactions.executeWithoutResult(tx -> {
            boolean before = tenantSwitch.enabled(tenantId);
            if (before != request.tenantEnabled()) {
                tenantSwitch.set(tenantId, request.tenantEnabled());
                audit.record("ai.tenant_switch_changed", "tenant", tenantId.toString(),
                        "AI switched " + (request.tenantEnabled() ? "on" : "off") + " for the workspace",
                        Map.of("from", before, "to", request.tenantEnabled()));
            }
        });
        return status.status(tenantId);
    }

    @GetMapping("/api/ai/calls")
    @PreAuthorize("hasAuthority('ai:read')")
    @Operation(summary = "AI calls of a month, or the trace of one run",
            description = "Without correlationId: the month's usage summary (month yyyy-MM, default the current UTC "
                    + "month) and its calls, newest first (keyset cursor). With correlationId: that run's calls and "
                    + "its trace; 404 trace_not_found for an unknown id.")
    public AiCallsResponse calls(@RequestParam(name = "month", required = false) String month,
            @RequestParam(name = "useCase", required = false) String useCase,
            @RequestParam(name = "mode", required = false) String mode,
            @RequestParam(name = "correlationId", required = false) UUID correlationId,
            @RequestParam(name = "cursor", required = false) String cursor) {
        if (correlationId != null) {
            return queries.trace(correlationId);
        }
        if (useCase != null) {
            try {
                AiUseCase.ofId(useCase);
            } catch (IllegalArgumentException e) {
                throw DomainException.badRequest("invalid_use_case", "useCase is template-draft or match-suggest.");
            }
        }
        if (mode != null && !Set.of("LIVE", "MOCK").contains(mode)) {
            throw DomainException.badRequest("invalid_mode", "mode is LIVE or MOCK.");
        }
        return queries.month(month, useCase, mode, cursor);
    }
}
