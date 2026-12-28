package app.mizan.ledger.internal;

import app.mizan.ledger.PeriodKind;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.GoLiveState;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The end of go-live, inside the posting of the GoLiveApproved event (docs/spec/ledger.md 11.6, D14): closes the
 * OPENING period and moves the entity APPROVED -> POSTED.
 */
@Component
class GoLiveFinisher {

    private final JdbcClient jdbc;
    private final PeriodCloser closer;
    private final LegalEntities entities;
    private final AuditLog audit;

    GoLiveFinisher(JdbcClient jdbc, PeriodCloser closer, LegalEntities entities, AuditLog audit) {
        this.jdbc = jdbc;
        this.closer = closer;
        this.entities = entities;
        this.audit = audit;
    }

    void finish(UUID entityId, UUID journalId, int lineCount) {
        LegalEntity entity = entities.find(entityId)
                .orElseThrow(() -> new PostingException("entity_not_found", "entity " + entityId + " not found"));
        if (entity.goLiveState() != GoLiveState.APPROVED) {
            throw new PostingException("golive_state", "the entity is " + entity.goLiveState() + ", not APPROVED");
        }
        UUID opening = jdbc.sql("select id from ledger.fiscal_period where entity_id = :entity and kind = :kind")
                .param("entity", entityId).param("kind", PeriodKind.OPENING.name())
                .query(UUID.class).optional()
                .orElseThrow(() -> new PostingException("period_not_found", "the entity has no OPENING period"));
        closer.close(opening, null);
        entities.setGoLiveState(entityId, GoLiveState.APPROVED, GoLiveState.POSTED);
        audit.recordForEntity(entityId, "ledger.opening_posted", "legal_entity", entityId.toString(),
                "Posted the opening journal and closed the OPENING period",
                Map.of("journalId", journalId.toString(), "lineCount", lineCount, "openingPeriodId", opening.toString()));
    }
}
