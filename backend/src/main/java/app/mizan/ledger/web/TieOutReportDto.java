package app.mizan.ledger.web;

import java.time.Instant;
import java.util.List;

/** The tie-outs of the current go-live files; {@code passed}: every blocking check passed. */
public record TieOutReportDto(boolean passed, Instant ranAt, List<TieOutCheckDto> checks) {
}
