package app.mizan.intake.internal.pipeline;

import app.mizan.intake.internal.pipeline.IntakeStore.LineRow;
import app.mizan.intake.internal.pipeline.IntakeStore.StatementRow;
import app.mizan.intake.web.StatementDtos.ChangeType;
import app.mizan.intake.web.StatementDtos.DiffSummaryView;
import app.mizan.intake.web.StatementDtos.FieldChangeView;
import app.mizan.intake.web.StatementDtos.LineChangeView;
import app.mizan.platform.web.CursorPage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Line diffs of two revisions of one business key (docs/spec/intake.md 8.13): lines match on {@code line_key}. */
final class StatementDiffs {

    private StatementDiffs() {
    }

    record Change(String key, ChangeType type, LineRow before, LineRow after) {
    }

    static List<Change> changes(IntakeStore store, StatementRow statement, StatementRow previous) {
        Map<String, LineRow> after = byKey(store.allLines(statement.id()));
        Map<String, LineRow> before = byKey(store.allLines(previous.id()));
        Set<String> keys = new TreeSet<>(after.keySet());
        keys.addAll(before.keySet());
        List<Change> changes = new ArrayList<>();
        for (String key : keys) {
            LineRow b = before.get(key);
            LineRow a = after.get(key);
            if (b == null) {
                changes.add(new Change(key, ChangeType.ADDED, null, a));
            } else if (a == null) {
                changes.add(new Change(key, ChangeType.REMOVED, b, null));
            } else if (!a.lineHash().equals(b.lineHash())) {
                changes.add(new Change(key, ChangeType.CHANGED, b, a));
            } else {
                changes.add(new Change(key, null, b, a));
            }
        }
        return changes;
    }

    static DiffSummaryView summary(IntakeStore store, StatementRow statement, StatementRow previous) {
        return summary(changes(store, statement, previous), statement, previous);
    }

    static DiffSummaryView summary(List<Change> changes, StatementRow statement, StatementRow previous) {
        int added = 0;
        int removed = 0;
        int changed = 0;
        int unchanged = 0;
        for (Change change : changes) {
            if (change.type() == null) {
                unchanged++;
            } else {
                switch (change.type()) {
                    case ADDED -> added++;
                    case REMOVED -> removed++;
                    case CHANGED -> changed++;
                }
            }
        }
        return new DiffSummaryView(added, removed, changed, unchanged,
                statement.computedNetMinor() - previous.computedNetMinor(), statement.currency());
    }

    static CursorPage<LineChangeView> page(List<Change> changes, Set<ChangeType> filter, String cursor, int limit,
            JsonMapper json) {
        String after = cursor == null ? null : Views.decodeCursor(cursor);
        List<LineChangeView> items = new ArrayList<>();
        String last = null;
        boolean more = false;
        for (Change change : changes) {
            if (change.type() == null || (filter != null && !filter.isEmpty() && !filter.contains(change.type()))) {
                continue;
            }
            if (after != null && change.key().compareTo(after) <= 0) {
                continue;
            }
            if (items.size() == limit) {
                more = true;
                break;
            }
            List<FieldChangeView> fields = change.type() == ChangeType.CHANGED
                    ? fields(json.readTree(change.before().payload()), json.readTree(change.after().payload()))
                    : List.of();
            items.add(new LineChangeView(change.key(), change.type(),
                    change.before() == null ? null : Views.line(change.before(), json),
                    change.after() == null ? null : Views.line(change.after(), json), fields));
            last = change.key();
        }
        return more ? CursorPage.of(items, Views.cursor(last)) : CursorPage.last(items);
    }

    /** JSON-pointer field changes between two payloads ({@code lineNo} left out). */
    static List<FieldChangeView> fields(JsonNode before, JsonNode after) {
        List<FieldChangeView> changes = new ArrayList<>();
        walk("", before, after, changes);
        return changes;
    }

    private static void walk(String path, JsonNode before, JsonNode after, List<FieldChangeView> out) {
        boolean beforeObject = before != null && before.isObject();
        boolean afterObject = after != null && after.isObject();
        if (beforeObject && afterObject) {
            Map<String, Boolean> names = new TreeMap<>();
            before.propertyNames().forEach(name -> names.put(name, true));
            after.propertyNames().forEach(name -> names.put(name, true));
            for (String name : names.keySet()) {
                if (path.isEmpty() && name.equals("lineNo")) {
                    continue;
                }
                walk(path + "/" + name.replace("~", "~0").replace("/", "~1"), before.get(name), after.get(name), out);
            }
            return;
        }
        String b = text(before);
        String a = text(after);
        if (b == null ? a != null : !b.equals(a)) {
            out.add(new FieldChangeView(path, b, a));
        }
    }

    private static String text(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        return node.isValueNode() ? node.asString() : node.toString();
    }

    private static Map<String, LineRow> byKey(List<LineRow> lines) {
        Map<String, LineRow> map = new LinkedHashMap<>();
        for (LineRow line : lines) {
            map.put(line.lineKey(), line);
        }
        return map;
    }
}
