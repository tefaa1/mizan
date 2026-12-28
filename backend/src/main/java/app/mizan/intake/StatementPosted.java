package app.mizan.intake;

import java.util.UUID;

/** Payload of {@link IntakeJobs#PROFITABILITY_STATEMENT_POSTED}: the statement moved to POSTED. */
public record StatementPosted(UUID entityId, UUID statementId) {
}
