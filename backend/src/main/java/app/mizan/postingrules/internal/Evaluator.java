package app.mizan.postingrules.internal;

import app.mizan.ledger.JournalComposer;
import app.mizan.ledger.JournalComposer.AccountRef;
import app.mizan.ledger.JournalComposer.LineDraft;
import app.mizan.ledger.LineKind;
import app.mizan.ledger.OpenItemKeys;
import app.mizan.postingrules.internal.ast.AccountExpr;
import app.mizan.postingrules.internal.ast.AmountExpr;
import app.mizan.postingrules.internal.ast.Condition;
import app.mizan.postingrules.internal.ast.ForEach;
import app.mizan.postingrules.internal.ast.KeyExpr;
import app.mizan.postingrules.internal.ast.LineTemplate;
import app.mizan.postingrules.internal.ast.Path;
import app.mizan.postingrules.internal.ast.Rule;
import app.mizan.postingrules.internal.ast.Template;
import app.mizan.postingrules.internal.ast.ValueExpr;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.MissingNode;

/**
 * Evaluates a rule against an event payload (docs/spec/ledger.md 12.3). Pure: no I/O. Amounts are {@code long} minor
 * units with exact arithmetic; a missing amount member, a non-integral number, an unparsable id or date and a key that
 * is not an open-item key reject the event ({@link EvaluationException}).
 */
public final class Evaluator {

    /** Why an event cannot be evaluated: the composer turns it into {@code Rejected(code, message)}. */
    public static final class EvaluationException extends RuntimeException {

        private final String code;

        public EvaluationException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    /** The scope chain of an evaluation: the current element and its parents up to the payload. */
    record Scope(JsonNode node, Scope parent) {

        JsonNode root() {
            Scope s = this;
            while (s.parent != null) {
                s = s.parent;
            }
            return s.node;
        }
    }

    private Evaluator() {
    }

    /** True when the rule's own condition holds for the payload. */
    public static boolean applies(Rule rule, JsonNode payload) {
        return holds(rule.when(), new Scope(payload, null));
    }

    /** The description of a rule for the payload. */
    public static String render(Template template, JsonNode payload) {
        return render(template, new Scope(payload, null));
    }

    /**
     * The draft lines of a line rule, in template order; zero NORMAL lines are dropped and {@code aggregate} lines
     * with equal (account, key, currency, party, kind, tax code) are merged at the position of the first one.
     */
    public static List<LineDraft> lines(Rule.LineRule rule, JsonNode payload) {
        Scope root = new Scope(payload, null);
        List<LineDraft> out = new ArrayList<>();
        Map<List<Object>, Integer> aggregated = new LinkedHashMap<>();
        for (LineTemplate template : rule.lines()) {
            for (Scope scope : elements(template.forEach(), root)) {
                if (!holds(template.when(), scope)) {
                    continue;
                }
                LineDraft line = line(template, scope);
                if (template.aggregate()) {
                    List<Object> key = java.util.Arrays.asList(line.account(), line.openItemKey(), line.currency(),
                            line.partyId(), line.kind(), line.taxCode(), line.taxRole(), line.taxKey(),
                            line.carrying());
                    Integer at = aggregated.get(key);
                    if (at != null) {
                        out.set(at, merge(out.get(at), line));
                        continue;
                    }
                    aggregated.put(key, out.size());
                }
                out.add(line);
            }
        }
        return out.stream().filter(l -> !isZero(l)).toList();
    }

    private static boolean isZero(LineDraft line) {
        boolean functionalZero = line.functionalAmountMinor() == null || line.functionalAmountMinor() == 0;
        return line.amountMinor() == 0 && functionalZero;
    }

    private static LineDraft merge(LineDraft a, LineDraft b) {
        Long functional = a.functionalAmountMinor() == null && b.functionalAmountMinor() == null ? null
                : Math.addExact(Objects.requireNonNullElse(a.functionalAmountMinor(), 0L),
                        Objects.requireNonNullElse(b.functionalAmountMinor(), 0L));
        LocalDate opened = a.itemOpenedOn() != null ? a.itemOpenedOn() : b.itemOpenedOn();
        return new LineDraft(a.account(), a.currency(), add(a.amountMinor(), b.amountMinor()), functional,
                a.openItemKey(), a.overflow() != null ? a.overflow() : b.overflow(), opened, a.partyId(), a.kind(),
                a.taxCode(), a.memo(), a.taxRole(), a.taxKey(), a.carrying());
    }

    private static LineDraft line(LineTemplate t, Scope scope) {
        AccountRef account = account(t.account(), scope);
        long amount = amount(t.amount(), scope);
        Long functional = t.functionalAmount() == null ? null : amount(t.functionalAmount(), scope);
        String currency = t.currency() != null ? value(t.currency(), scope) : textOrNull(resolve(Path.parse("$.currency"), scope));
        String key = key(t.key(), scope);
        JournalComposer.Overflow overflow = null;
        if (t.overflow() != null && key != null) {
            overflow = new JournalComposer.Overflow(account(t.overflow().account(), scope), key(t.overflow().key(), scope));
        }
        UUID party = t.party() == null ? null : uuid(value(t.party(), scope), "party");
        LocalDate opened = t.itemOpenedOn() == null ? null : date(value(t.itemOpenedOn(), scope), "itemOpenedOn");
        String taxCode = t.taxCode() == null ? null : blankToNull(value(t.taxCode(), scope));
        String memo = t.memo() == null ? null : blankToNull(render(t.memo(), scope));
        LineKind kind = t.kind();
        String taxRole = null;
        String taxKey = null;
        if (t.tax() != null && taxCode != null) {
            taxKey = blankToNull(value(t.tax().key(), scope));
            taxRole = taxKey == null ? null : t.tax().role();
            if (taxKey != null && (taxKey.length() < 3 || taxKey.length() > 200)) {
                throw new EvaluationException("payload_invalid", "tax key length: '" + taxKey + "'");
            }
        }
        boolean carrying = t.carrying();
        if (carrying) {
            functional = null;
            if (key == null || currency == null) {
                throw new EvaluationException("payload_invalid", "a CARRYING line needs a key and a currency");
            }
        }
        return new LineDraft(account, blankToNull(currency), amount, functional, key, overflow, opened, party, kind,
                taxCode, memo, taxRole, taxKey, carrying);
    }

    // ------------------------------------------------------------------ iteration

    static List<Scope> elements(ForEach forEach, Scope scope) {
        if (forEach == null) {
            return List.of(scope);
        }
        List<Scope> current = List.of(scope);
        for (Path segment : forEach.segments()) {
            List<Scope> next = new ArrayList<>();
            for (Scope s : current) {
                JsonNode array = resolve(segment, s);
                if (array.isMissingNode() || array.isNull()) {
                    continue;
                }
                if (!array.isArray()) {
                    throw new EvaluationException("payload_invalid", segment + ": not an array");
                }
                for (JsonNode element : array) {
                    next.add(new Scope(element, s));
                }
            }
            current = next;
        }
        return current;
    }

    // ------------------------------------------------------------------ expressions

    static long amount(AmountExpr expr, Scope scope) {
        return switch (expr) {
            case AmountExpr.PathAmount p -> {
                JsonNode node = resolve(p.path(), scope);
                if (node.isMissingNode()) {
                    throw new EvaluationException("payload_invalid", p.path() + ": missing");
                }
                if (node.isNull()) {
                    yield 0L;
                }
                if (!node.isIntegralNumber() || !node.canConvertToLong()) {
                    throw new EvaluationException("payload_invalid", p.path() + ": not an integral amount");
                }
                yield node.longValue();
            }
            case AmountExpr.ConstAmount c -> c.value();
            case AmountExpr.Neg n -> negate(amount(n.of(), scope));
            case AmountExpr.Add a -> {
                long sum = 0;
                for (AmountExpr term : a.terms()) {
                    sum = add(sum, amount(term, scope));
                }
                yield sum;
            }
            case AmountExpr.Sum s -> {
                long sum = 0;
                for (Scope element : elements(s.over(), scope)) {
                    sum = add(sum, amount(s.of(), element));
                }
                yield sum;
            }
            case AmountExpr.Signed s -> {
                String side = value(s.side(), scope);
                long a = amount(s.amount(), scope);
                if ("DEBIT".equals(side)) {
                    yield a;
                }
                if ("CREDIT".equals(side)) {
                    yield negate(a);
                }
                throw new EvaluationException("payload_invalid", "side is DEBIT or CREDIT, not '" + side + "'");
            }
            case AmountExpr.Max0 m -> Math.max(amount(m.of(), scope), 0L);
            case AmountExpr.Min0 m -> Math.min(amount(m.of(), scope), 0L);
        };
    }

    static boolean holds(Condition condition, Scope scope) {
        return switch (condition) {
            case Condition.Always a -> true;
            case Condition.Compare c -> {
                long l = amount(c.left(), scope);
                long r = amount(c.right(), scope);
                yield switch (c.op()) {
                    case GT -> l > r;
                    case LT -> l < r;
                    case GE -> l >= r;
                    case LE -> l <= r;
                };
            }
            case Condition.Equals e -> Objects.equals(value(e.left(), scope), value(e.right(), scope)) != e.negated();
            case Condition.Exists e -> {
                JsonNode node = resolve(e.path(), scope);
                yield !node.isMissingNode() && !node.isNull();
            }
            case Condition.In in -> in.values().contains(value(in.value(), scope));
            case Condition.And and -> and.all().stream().allMatch(c -> holds(c, scope));
            case Condition.Or or -> or.any().stream().anyMatch(c -> holds(c, scope));
            case Condition.Not not -> !holds(not.condition(), scope);
        };
    }

    static AccountRef account(AccountExpr expr, Scope scope) {
        return switch (expr) {
            case AccountExpr.SystemKey k -> new JournalComposer.BySystemKey(k.key());
            case AccountExpr.SystemKeyTemplate t -> new JournalComposer.BySystemKey(systemKey(render(t.template(), scope)));
            case AccountExpr.Code c -> {
                String code = render(c.template(), scope);
                if (code.isBlank()) {
                    throw new EvaluationException("payload_invalid", "account code is empty");
                }
                yield new JournalComposer.ByCode(code);
            }
            case AccountExpr.Id i -> new JournalComposer.ById(uuid(render(i.template(), scope), "account id"));
            case AccountExpr.KeyOf k -> {
                String key = key(k.key(), scope);
                if (key == null) {
                    throw new EvaluationException("payload_invalid", "keyOf: the key is missing");
                }
                try {
                    yield new JournalComposer.BySystemKey(OpenItemKeys.controlAccountOf(key));
                } catch (IllegalArgumentException e) {
                    throw new EvaluationException("payload_invalid", e.getMessage());
                }
            }
            case AccountExpr.SystemKeyPath p -> {
                String key = textOrNull(resolve(p.path(), scope));
                if (key == null) {
                    throw new EvaluationException("payload_invalid", p.path() + ": missing system key");
                }
                yield new JournalComposer.BySystemKey(systemKey(key));
            }
        };
    }

    static String key(KeyExpr expr, Scope scope) {
        String key = switch (expr) {
            case KeyExpr.NoKey n -> null;
            case KeyExpr.KeyPath p -> blankToNull(textOrNull(resolve(p.path(), scope)));
            case KeyExpr.KeyTemplate t -> render(t.template(), scope);
        };
        if (key != null && !OpenItemKeys.isValid(key)) {
            throw new EvaluationException("payload_invalid", "not an open-item key: '" + key + "'");
        }
        return key;
    }

    static String value(ValueExpr expr, Scope scope) {
        return switch (expr) {
            case ValueExpr.ConstValue c -> c.value();
            case ValueExpr.PathValue p -> textOrNull(resolve(p.path(), scope));
            case ValueExpr.TemplateValue t -> render(t.template(), scope);
        };
    }

    static String render(Template template, Scope scope) {
        StringBuilder out = new StringBuilder();
        for (Template.Part part : template.parts()) {
            switch (part) {
                case Template.Literal l -> out.append(l.text());
                case Template.Placeholder p -> {
                    String text = textOrNull(resolve(p.path(), scope));
                    if (text == null) {
                        continue;
                    }
                    if (p.format() != null) {
                        text = date(text, p.path().toString()).format(DateTimeFormatter.ofPattern(p.format()));
                    }
                    out.append(text);
                }
            }
        }
        return out.toString();
    }

    // ------------------------------------------------------------------ paths

    static JsonNode resolve(Path path, Scope scope) {
        JsonNode node = switch (path.anchor()) {
            case ROOT -> scope.root();
            case PARENT -> scope.parent() == null ? scope.root() : scope.parent().node();
            case CURRENT -> {
                String first = path.names().getFirst();
                Scope s = scope;
                while (s != null && (s.node() == null || !s.node().isObject() || !s.node().has(first))) {
                    s = s.parent();
                }
                yield s == null ? MissingNode.getInstance() : s.node();
            }
        };
        for (String name : path.names()) {
            if (node == null || !node.isObject() || !node.has(name)) {
                return MissingNode.getInstance();
            }
            node = node.get(name);
        }
        return node;
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (node.isContainer()) {
            throw new EvaluationException("payload_invalid", "expected a value, found " + node.getNodeType());
        }
        return node.isString() ? node.stringValue() : node.asString();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static String systemKey(String key) {
        if (key == null || !key.matches("^[A-Z][A-Z0-9_]*$")) {
            throw new EvaluationException("payload_invalid", "not a system key: '" + key + "'");
        }
        return key;
    }

    private static UUID uuid(String text, String what) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            UUID id = UUID.fromString(text);
            if (!id.toString().equalsIgnoreCase(text)) {
                throw new IllegalArgumentException(text);
            }
            return id;
        } catch (IllegalArgumentException e) {
            throw new EvaluationException("payload_invalid", what + ": not a UUID: '" + text + "'");
        }
    }

    private static LocalDate date(String text, String what) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new EvaluationException("payload_invalid", what + ": not an ISO date: '" + text + "'");
        }
    }

    private static long add(long a, long b) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException e) {
            throw new EvaluationException("amount_overflow", "amount overflow");
        }
    }

    private static long negate(long a) {
        try {
            return Math.negateExact(a);
        } catch (ArithmeticException e) {
            throw new EvaluationException("amount_overflow", "amount overflow");
        }
    }
}
