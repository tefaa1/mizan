/**
 * AI feature A (docs/spec/r3.md section 4): drafts a template for a layout nobody has mapped. The model proposes a
 * closed {@link app.mizan.intake.ai.TemplateDraft} from a masked copy of the file; validators A1-A7 check it cell by
 * cell and the statement oracle (A8) decides on the real file. A person activates the DRAFT, and later files of the
 * layout need no AI. Every bean here exists only when {@code app.ai.mode} is not {@code off}; the manual mapper does the
 * same work without this package.
 */
package app.mizan.intake.ai;
