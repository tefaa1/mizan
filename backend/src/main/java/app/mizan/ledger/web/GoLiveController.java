package app.mizan.ledger.web;

import app.mizan.ledger.BusinessEventTypes;
import app.mizan.ledger.internal.golive.GoLiveData;
import app.mizan.ledger.internal.golive.GoLiveReader;
import app.mizan.ledger.internal.golive.GoLiveService;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.entity.LegalEntity;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Go-live (screen 4; PRODUCT 4.5). docs/spec/ledger.md 11. */
@RestController
@Tag(name = LedgerWeb.TAG, description = LedgerWeb.TAG_DESCRIPTION)
public class GoLiveController {

    private final JdbcClient jdbc;
    private final EntityContext entities;
    private final GoLiveReader reader;
    private final GoLiveService service;
    private final Approvals approvals;

    GoLiveController(JdbcClient jdbc, EntityContext entities, GoLiveReader reader, GoLiveService service,
            Approvals approvals) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.reader = reader;
        this.service = service;
        this.approvals = approvals;
    }

    @GetMapping("/api/go-live")
    @PreAuthorize("hasAuthority('ledger:read')")
    @Operation(summary = "Go-live of the current entity: state, files, totals, the tie-outs computed now, the pending "
            + "approval and the opening journal once posted")
    @Transactional(readOnly = true)
    public GoLiveDto get() {
        LegalEntity entity = entities.requireEntity();
        GoLiveData data = reader.read(entity);
        FiscalPeriodDto opening = jdbc.sql("""
                        select * from ledger.fiscal_period where entity_id = :entity and kind = 'OPENING'
                        """)
                .param("entity", entity.id())
                .query((rs, n) -> PeriodsController.period(rs)).optional().orElse(null);
        List<GoLiveFileDto> files = data.files().stream().map(f -> new GoLiveFileDto(f.statementId(),
                f.importFileId(), f.kind(), f.fileName(), f.statementRef(), f.revision(), f.lineCount(),
                f.documentId(), f.publishedAt())).toList();
        long tbDebit = data.trialBalance().stream().mapToLong(l -> Math.max(l.amountMinor(), 0)).sum();
        long tbCredit = data.trialBalance().stream().mapToLong(l -> Math.max(-l.amountMinor(), 0)).sum();
        Set<String> control = new HashSet<>();
        data.chart().stream().filter(GoLiveData.ChartAccount::control).forEach(a -> control.add(a.code()));
        List<GoLiveData.ItemLine> items = data.items().stream().filter(i -> control.contains(i.accountCode()))
                .toList();
        GoLiveTotalsDto totals = new GoLiveTotalsDto(tbDebit, tbCredit, items.size(),
                items.stream().mapToLong(GoLiveData.ItemLine::amountMinor).sum(), entity.functionalCurrency());
        GoLiveApprovalDto approval = approvals.findPending(ApprovalSubjectTypes.GO_LIVE, entity.id())
                .map(r -> new GoLiveApprovalDto(r.id(), r.state().name(), r.makerId(), r.createdAt()))
                .orElse(null);
        UUID openingJournal = jdbc.sql("""
                        select j.id from ledger.journal j
                        join ledger.business_event e on e.id = j.business_event_id
                        where e.entity_id = :entity and e.event_key = :key and j.kind = 'RULE'
                        order by j.generation desc limit 1
                        """)
                .param("entity", entity.id())
                .param("key", BusinessEventTypes.GO_LIVE_APPROVED + ":" + entity.id())
                .query(UUID.class).optional().orElse(null);
        return new GoLiveDto(entity.id(), entity.code(), entity.goLiveState(), entity.cutOverDate(), opening, files,
                totals, service.report(entity.id()), approval, openingJournal);
    }

    @PostMapping("/api/go-live/tie-outs")
    @PreAuthorize("hasAuthority('golive:prepare')")
    @Operation(summary = "Run the go-live tie-outs: IMPORTED -> TIED_OUT when every blocking check passes, "
            + "TIED_OUT -> IMPORTED when one fails (a pending approval is cancelled)")
    public TieOutRunDto runTieOuts() {
        return service.runTieOuts(entities.requireEntityId());
    }

    @PostMapping("/api/go-live/submit")
    @PreAuthorize("hasAuthority('golive:prepare')")
    @Operation(summary = "Submit the opening balances for approval (GO_LIVE request with the frozen lines)")
    public GoLiveSubmissionDto submit(@Valid @RequestBody GoLiveSubmitRequest request) {
        return service.submit(entities.requireEntityId(), request.note());
    }
}
