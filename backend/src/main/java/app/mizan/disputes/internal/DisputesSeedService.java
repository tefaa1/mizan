package app.mizan.disputes.internal;

import app.mizan.disputes.DisputesSeedApi;
import app.mizan.disputes.ExceptionDraft;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Service;

/** The seed hooks of {@link DisputesSeedApi}. */
@Service
class DisputesSeedService implements DisputesSeedApi {

    private final ExceptionsService exceptions;
    private final Detectors detectors;

    DisputesSeedService(ExceptionsService exceptions, Detectors detectors) {
        this.exceptions = exceptions;
        this.detectors = detectors;
    }

    @Override
    public int raise(List<ExceptionDraft> drafts) {
        return exceptions.raise(drafts).raised().size();
    }

    @Override
    public DetectSummary detect(LocalDate asOf) {
        Detectors.Result result = detectors.detect(asOf);
        return new DetectSummary(result.raised(), result.expired(), result.writeOffsProposed(), result.escalated());
    }
}
