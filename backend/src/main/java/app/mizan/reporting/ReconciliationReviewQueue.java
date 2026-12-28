package app.mizan.reporting;

import java.time.LocalDate;

/** The review queue of the matching workbench: proposals waiting for a checker and ambiguous proposals. */
public record ReconciliationReviewQueue(long waiting, long ambiguous, LocalDate oldestProposedOn) {
}
