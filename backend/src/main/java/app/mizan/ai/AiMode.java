package app.mizan.ai;

/**
 * The resolved runtime mode inside the ai module. "Off" means that no ai bean exists. Not
 * {@code app.mizan.platform.ai.AiMode}, which is the configuration value; features never see either.
 */
public enum AiMode {
    LIVE,
    MOCK
}
