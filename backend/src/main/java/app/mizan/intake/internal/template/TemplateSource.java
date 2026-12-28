package app.mizan.intake.internal.template;

/** Where a template version came from ({@code import_template.source}). */
public enum TemplateSource {
    /** Installed ACTIVE by the seed builder (author: the system user). */
    SEED,
    /** Saved by the manual mapper ({@code POST /api/import-files/{id}/mapping}). */
    MAPPER,
    /** Proposed by the deterministic baseline (header synonyms and type detectors); never activates by itself. */
    BASELINE,
    /** Drafted by AI feature A (R3); never activates by itself. */
    AI_DRAFT
}
