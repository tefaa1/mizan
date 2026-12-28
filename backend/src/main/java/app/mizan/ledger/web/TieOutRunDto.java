package app.mizan.ledger.web;

import app.mizan.platform.entity.GoLiveState;

/** Result of {@code POST /api/go-live/tie-outs}: the report and the entity's go-live state after the run. */
public record TieOutRunDto(GoLiveState state, TieOutReportDto report) {
}
