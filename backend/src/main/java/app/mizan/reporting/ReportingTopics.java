package app.mizan.reporting;

/** SSE topic of the reporting module (SPEC 2.9). */
public final class ReportingTopics {

    /** Topic {@code cockpit}: the cockpit's tiles may have changed; needs {@code reports:read}. */
    public static final String COCKPIT = "cockpit";

    /** Event {@code cockpit.changed} with {@code {"asOfDate": "2026-12-16"}}. */
    public static final String COCKPIT_CHANGED = "cockpit.changed";

    /** Permission a subscriber of {@link #COCKPIT} needs. */
    public static final String REQUIRED_PERMISSION = "reports:read";

    private ReportingTopics() {
    }
}
