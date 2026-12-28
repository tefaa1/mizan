package app.mizan.ledger.internal.golive;

import app.mizan.ledger.LedgerJobs;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.GoLiveState;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.web.DomainException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Job {@code ledger.golive-file-published} (docs/spec/ledger.md 11.2): a go-live file was published or replaced, so
 * the entity is (again) IMPORTED; a pending GO_LIVE request is cancelled.
 */
@Component
class GoLiveFilePublishedHandler implements JobHandler {

    private static final Logger log = LoggerFactory.getLogger(GoLiveFilePublishedHandler.class);

    private final LegalEntities entities;
    private final GoLiveService goLive;
    private final AuditLog audit;

    GoLiveFilePublishedHandler(LegalEntities entities, GoLiveService goLive, AuditLog audit) {
        this.entities = entities;
        this.goLive = goLive;
        this.audit = audit;
    }

    @Override
    public String type() {
        return LedgerJobs.GOLIVE_FILE_PUBLISHED;
    }

    @Override
    public void handle(JsonNode payload) {
        String kind = payload.path("kind").asString("");
        if (!GoLiveReader.KINDS.contains(kind)) {
            log.info("Ignoring statement kind {} on {}", kind, LedgerJobs.GOLIVE_FILE_PUBLISHED);
            return;
        }
        UUID entityId = UUID.fromString(payload.path("entityId").asString());
        String statementId = payload.path("statementId").asString();
        try {
            apply(entityId, statementId, payload);
        } catch (DomainException e) {
            if (!"golive_state_changed".equals(e.code())) {
                throw e;
            }
            apply(entityId, statementId, payload);
        }
    }

    private void apply(UUID entityId, String statementId, JsonNode payload) {
        LegalEntity entity = entities.find(entityId)
                .orElseThrow(() -> DomainException.notFound("legal_entity", entityId));
        GoLiveState state = entity.goLiveState();
        if (state == GoLiveState.APPROVED || state == GoLiveState.POSTED) {
            audit.recordForEntity(entityId, "ledger.golive_file_ignored", "legal_entity", entityId.toString(),
                    "Go-live file ignored: the go-live is " + state, Map.of("statementId", statementId));
            return;
        }
        if (state == GoLiveState.NOT_STARTED && goLive.hasAllFiles(entityId)) {
            entities.setGoLiveState(entityId, GoLiveState.NOT_STARTED, GoLiveState.IMPORTED);
        } else if (state == GoLiveState.TIED_OUT) {
            goLive.cancelPending(entityId, "go-live file replaced");
            entities.setGoLiveState(entityId, GoLiveState.TIED_OUT, GoLiveState.IMPORTED);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("statementId", statementId);
        data.put("kind", payload.path("kind").asString());
        data.put("revision", payload.path("revision").asInt());
        JsonNode supersedes = payload.get("supersedesStatementId");
        data.put("supersedesStatementId", supersedes == null || supersedes.isNull() ? null : supersedes.asString());
        audit.recordForEntity(entityId, "ledger.golive_file_received", "legal_entity", entityId.toString(),
                "Go-live file received", data);
    }
}
