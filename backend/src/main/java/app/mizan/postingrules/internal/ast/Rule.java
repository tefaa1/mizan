package app.mizan.postingrules.internal.ast;

import java.util.List;
import java.util.Objects;

/** A rule of a ruleset: line templates, or the reversal of another event's journal. */
public sealed interface Rule {

    String id();

    String event();

    Condition when();

    /** Posts the evaluated line templates. */
    record LineRule(String id, String event, Condition when, Template description, List<LineTemplate> lines,
            app.mizan.ledger.JournalKind journalKind) implements Rule {

        public LineRule {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(event, "event");
            Objects.requireNonNull(when, "when");
            Objects.requireNonNull(description, "description");
            lines = List.copyOf(lines);
            journalKind = journalKind == null ? app.mizan.ledger.JournalKind.RULE : journalKind;
        }
    }

    /** Reverses the live journal of the event whose key {@code eventKey} renders to. */
    record ReverseRule(String id, String event, Condition when, Template eventKey, Template description)
            implements Rule {

        public ReverseRule {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(event, "event");
            Objects.requireNonNull(when, "when");
            Objects.requireNonNull(eventKey, "eventKey");
            Objects.requireNonNull(description, "description");
        }
    }
}
