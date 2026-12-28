package app.mizan.ai;

/** The use cases of the gateway; their output records live in the feature modules. */
public enum AiUseCase {

    TEMPLATE_DRAFT("template-draft"),
    MATCH_SUGGEST("match-suggest");

    private final String id;

    AiUseCase(String id) {
        this.id = id;
    }

    /** The stored, configured and fixture-folder form, e.g. {@code template-draft}. */
    public String id() {
        return id;
    }

    public static AiUseCase ofId(String id) {
        for (AiUseCase useCase : values()) {
            if (useCase.id.equals(id)) {
                return useCase;
            }
        }
        throw new IllegalArgumentException("unknown AI use case: " + id);
    }
}
