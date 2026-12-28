package app.mizan.postingrules;

import java.util.UUID;

/** Installs the system rulesets of an entity (seed builder; entity creation in R2). Implemented in the build phase. */
public interface PostingRulesets {

    /**
     * Installs the entity's country-pack ruleset ({@link SystemRulesets#EG_SYSTEM} for EG) and the
     * {@link SystemRulesets#OPENING} ruleset as SYSTEM, ACTIVE version 1, effective from the OPENING period's start
     * date. Each definition is parsed and validated before it is stored; idempotent per (entity, code, definition
     * hash). Requires the entity in scope; audited as {@code postingrules.ruleset_installed}.
     */
    void installSystemRulesets(UUID entityId);
}
