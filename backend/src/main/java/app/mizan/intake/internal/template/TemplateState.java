package app.mizan.intake.internal.template;

import java.util.EnumSet;
import java.util.Set;

/**
 * State of a template version ({@code import_template.state}, PRODUCT 4.1): {@code DRAFT -> ACTIVE -> SUSPENDED ->
 * ACTIVE | RETIRED}. A DRAFT becomes ACTIVE only through a human activation after its preview passed the oracle (and,
 * when the preview was UNVERIFIED, after a passed spot check); a later file with the template's layout that fails the
 * oracle suspends it; activating version n+1 retires version n; a DRAFT that is never activated can be retired.
 */
public enum TemplateState {
    DRAFT,
    ACTIVE,
    SUSPENDED,
    RETIRED;

    public Set<TemplateState> next() {
        return switch (this) {
            case DRAFT -> EnumSet.of(ACTIVE, RETIRED);
            case ACTIVE -> EnumSet.of(SUSPENDED, RETIRED);
            case SUSPENDED -> EnumSet.of(ACTIVE, RETIRED);
            case RETIRED -> EnumSet.noneOf(TemplateState.class);
        };
    }

    public boolean canMoveTo(TemplateState target) {
        return next().contains(target);
    }
}
