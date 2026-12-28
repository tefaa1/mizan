package app.mizan.intake.web;

/**
 * Wire strings of the permissions intake checks (SPEC 3.4; the platform's {@code Permission} enum is the source of
 * truth, {@code IntakeWebContractTest} checks that each names one) and the {@code @PreAuthorize} expressions of the
 * endpoints (compile-time constants, so annotations can use them).
 */
public final class IntakePermissions {

    /** Read import files, templates and statements. */
    public static final String INTAKE_READ = "intake:read";

    /** Upload files and request spot checks. */
    public static final String INTAKE_UPLOAD = "intake:upload";

    /** Save mappings as DRAFT templates. */
    public static final String TEMPLATES_AUTHOR = "templates:author";

    /** Activate a template version (not an approval permission). */
    public static final String TEMPLATES_ACTIVATE = "templates:activate";

    /** Decide a SPOT_CHECK approval (approval permission; never the template author). */
    public static final String INTAKE_SPOTCHECK = "intake:spotcheck";

    /** Decide a STATEMENT_REVISION approval (approval permission). */
    public static final String STATEMENTS_APPROVE_REVISION = "statements:approve-revision";

    public static final String HAS_INTAKE_READ = "hasAuthority('" + INTAKE_READ + "')";
    public static final String HAS_INTAKE_UPLOAD = "hasAuthority('" + INTAKE_UPLOAD + "')";
    public static final String HAS_TEMPLATES_AUTHOR = "hasAuthority('" + TEMPLATES_AUTHOR + "')";
    public static final String HAS_TEMPLATES_ACTIVATE = "hasAuthority('" + TEMPLATES_ACTIVATE + "')";

    private IntakePermissions() {
    }
}
