package app.mizan.ledger.web;

import app.mizan.platform.entity.GoLiveState;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The go-live of the current entity (screen 4): state, cut-over and OPENING period, the imported files and their totals,
 * the tie-outs computed now (read-only; {@code POST /api/go-live/tie-outs} records them and moves the state), the
 * approval request and, once POSTED, the opening journal.
 */
public record GoLiveDto(
        UUID entityId,
        String entityCode,
        GoLiveState state,
        LocalDate cutOverDate,
        FiscalPeriodDto openingPeriod,
        List<GoLiveFileDto> files,
        GoLiveTotalsDto totals,
        TieOutReportDto tieOuts,
        GoLiveApprovalDto approval,
        UUID openingJournalId) {
}
