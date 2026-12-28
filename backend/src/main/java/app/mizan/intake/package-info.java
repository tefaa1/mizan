/**
 * Statement intake (SPEC 5.4, design in {@code docs/spec/intake.md}): turns provider, bank, courier-response and
 * go-live files into verified canonical statement lines.
 *
 * <p>This base package is the module's public API:
 * <ul>
 *   <li>the statement model other modules read through the SQL contract ({@code intake.v_import_file},
 *       {@code intake.v_statement}, {@code intake.v_statement_line}): {@link app.mizan.intake.StatementKind},
 *       {@link app.mizan.intake.StatementState}, {@link app.mizan.intake.ImportFileState},
 *       {@link app.mizan.intake.OracleMethod}, {@link app.mizan.intake.LineType};</li>
 *   <li>the canonical lines ({@link app.mizan.intake.CanonicalLine}, one record per kind), which
 *       {@code v_statement_line.payload} stores as JSON;</li>
 *   <li>the jobs of SPEC 4.2: {@link app.mizan.intake.IntakeJobs} with the payloads
 *       {@link app.mizan.intake.StatementPublished} (intake enqueues it for the consumer of each kind) and
 *       {@link app.mizan.intake.TransitionStatement} (consumers enqueue it to move a statement);</li>
 *   <li>{@link app.mizan.intake.IntakeApi} for the seed builder.</li>
 * </ul>
 * Business modules never call intake's beans: they read the views and exchange the jobs above (docs/spec/lanes.md).
 * Intake submits no business events (SPEC 4.3).
 */
// SPEC 4.1 (Modulith-verified): the only modules this one may use. ai only from package intake.ai (r3.md 2.2).
@ApplicationModule(allowedDependencies = {"platform :: *", "ai"})
package app.mizan.intake;

import org.springframework.modulith.ApplicationModule;
