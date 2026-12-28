/**
 * The template DSL, version 1 (docs/spec/intake.md section 6, JSON Schema in section 6.8): a closed description of how
 * to read one statement layout into canonical lines. No code, no regular expressions: every choice is an enum or a
 * literal (header text, cell reference, label). {@link app.mizan.intake.internal.template.TemplateDsl} is the root;
 * {@link app.mizan.intake.internal.template.TemplateDslCodec} reads and writes it strictly (unknown properties fail).
 *
 * <p>Internal to the intake module. The seed builder hands templates over as JSON
 * ({@link app.mizan.intake.IntakeApi.TemplateInstall#dsl()}); the R1 layouts are under
 * {@code src/main/resources/intake/templates/}.
 */
package app.mizan.intake.internal.template;
