package app.mizan.disputes.web;

/**
 * Wire strings of the permissions the disputes endpoints check (SPEC 3.4), as compile-time constants for
 * {@code @PreAuthorize}. {@code DisputesPermissionsTest} checks that each names a platform {@code Permission}.
 */
public final class DisputesPermissions {

    /** Read exceptions, claims, evidence and recoveries: owner, finance manager, accountant, analyst, treasurer, auditor. */
    public static final String DISPUTES_READ = "disputes:read";

    /** Dismiss exceptions, create, submit and acknowledge claims, record recoveries: finance manager, analyst. */
    public static final String CLAIMS_MANAGE = "claims:manage";

    /** Request a write-off (decided through the approvals inbox): finance manager, analyst. */
    public static final String WRITEOFFS_REQUEST = "writeoffs:request";

    /** Accept a provider's rejection of a claim line: finance manager. */
    public static final String CLAIMS_ACCEPT_REJECTION = "claims:accept-rejection";

    static final String HAS_DISPUTES_READ = "hasAuthority('" + DISPUTES_READ + "')";
    static final String HAS_CLAIMS_MANAGE = "hasAuthority('" + CLAIMS_MANAGE + "')";
    static final String HAS_WRITEOFFS_REQUEST = "hasAuthority('" + WRITEOFFS_REQUEST + "')";
    static final String HAS_CLAIMS_ACCEPT_REJECTION = "hasAuthority('" + CLAIMS_ACCEPT_REJECTION + "')";

    private DisputesPermissions() {
    }
}
