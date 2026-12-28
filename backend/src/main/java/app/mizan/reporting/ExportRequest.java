package app.mizan.reporting;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * {@code POST /api/exports}: the target format, the fiscal period code ("2026-11" or "OPENING") and the scope (null =
 * SUBLEDGER).
 */
public record ExportRequest(
        @NotNull ExportTarget target,
        @NotNull @Pattern(regexp = "^(OPENING|[0-9]{4}-(0[1-9]|1[0-2]))$") String period,
        ExportScope scope) {

    public ExportRequest(ExportTarget target, String period) {
        this(target, period, null);
    }

    /** The scope, SUBLEDGER when absent. */
    public ExportScope effectiveScope() {
        return scope == null ? ExportScope.SUBLEDGER : scope;
    }
}
