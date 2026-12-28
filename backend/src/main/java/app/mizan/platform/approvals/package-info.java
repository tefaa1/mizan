/**
 * Approvals: maker-checker requests with policy-driven levels ({@link app.mizan.platform.approvals.Approvals}) and the
 * per-subject SPI ({@link app.mizan.platform.approvals.ApprovalSubjectHandler}). The database backs segregation of
 * duties: a decision by the maker raises MZ004.
 *
 * <p>Exposed to the other application modules as the named interface {@code platform-approvals}.
 */
@NamedInterface("platform-approvals")
package app.mizan.platform.approvals;

import org.springframework.modulith.NamedInterface;
