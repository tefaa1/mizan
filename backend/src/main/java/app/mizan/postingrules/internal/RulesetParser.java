package app.mizan.postingrules.internal;

import app.mizan.ledger.BusinessEventTypes;
import app.mizan.ledger.LineKind;
import app.mizan.ledger.OpenItemKeys;
import app.mizan.postingrules.RulesetPurpose;
import app.mizan.postingrules.internal.ast.AccountExpr;
import app.mizan.postingrules.internal.ast.AmountExpr;
import app.mizan.postingrules.internal.ast.Condition;
import app.mizan.postingrules.internal.ast.ForEach;
import app.mizan.postingrules.internal.ast.KeyExpr;
import app.mizan.postingrules.internal.ast.LineTemplate;
import app.mizan.postingrules.internal.ast.Path;
import app.mizan.postingrules.internal.ast.Rule;
import app.mizan.postingrules.internal.ast.RulesetDef;
import app.mizan.postingrules.internal.ast.Template;
import app.mizan.postingrules.internal.ast.ValueExpr;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * Parses a ruleset definition (docs/spec/ledger.md 12.1) into the sealed AST, strictly: unknown members, wrong types,
 * unknown line kinds or event types, a {@code forEach} that is not an array path, an invalid key prefix and (when a
 * chart is given) a system key missing from the chart are errors with the rule id and a JSON pointer.
 */
public final class RulesetParser {

    /** A problem in a definition. */
    public record ParseError(String ruleId, String pointer, String message) {

        @Override
        public String toString() {
            return (ruleId == null ? "" : ruleId + " ") + pointer + ": " + message;
        }
    }

    /** The parse result: the AST when there are no errors. */
    public record Result(RulesetDef definition, List<ParseError> errors) {

        public Result {
            errors = List.copyOf(errors);
        }

        public boolean ok() {
            return errors.isEmpty() && definition != null;
        }

        /** The definition, or {@link IllegalArgumentException} listing the errors. */
        public RulesetDef orThrow() {
            if (!ok()) {
                throw new IllegalArgumentException("Invalid ruleset: " + errors);
            }
            return definition;
        }
    }

    private static final Set<String> TOP = Set.of("format", "code", "countryPack", "purpose", "rules", "nameEn",
            "nameAr", "description");
    private static final Set<String> LINE_RULE = Set.of("id", "event", "when", "description", "lines", "journalKind");
    private static final Set<String> REVERSE_RULE = Set.of("id", "event", "when", "reverse");
    private static final Set<String> LINE = Set.of("forEach", "when", "account", "amount", "functionalAmount",
            "currency", "key", "overflow", "party", "itemOpenedOn", "taxCode", "memo", "kind", "aggregate", "note", "tax");
    private static final Set<String> KEY_PREFIXES = Set.copyOf(OpenItemKeys.ALL_PREFIXES);

    private final Set<String> knownSystemKeys;
    private final List<ParseError> errors = new ArrayList<>();
    private String ruleId;

    private RulesetParser(Set<String> knownSystemKeys) {
        this.knownSystemKeys = knownSystemKeys;
    }

    /** Parses without a chart check. */
    public static Result parse(JsonNode definition) {
        return parse(definition, null);
    }

    /**
     * Parses and checks every system key against {@code knownSystemKeys} (the entity's chart; null = no check).
     */
    public static Result parse(JsonNode definition, Set<String> knownSystemKeys) {
        RulesetParser parser = new RulesetParser(knownSystemKeys);
        RulesetDef def = parser.ruleset(definition);
        return new Result(parser.errors.isEmpty() ? def : null, parser.errors);
    }

    private RulesetDef ruleset(JsonNode node) {
        if (node == null || !node.isObject()) {
            error("", "a ruleset is a JSON object");
            return null;
        }
        members(node, "", TOP);
        int format = (int) integral(node, "/format", "format", true, 1);
        if (format != 1) {
            error("/format", "only format 1 is supported");
        }
        String code = text(node, "/code", "code", true);
        if (code != null && !code.matches("^[A-Z][A-Z0-9-]{1,39}$")) {
            error("/code", "invalid ruleset code");
        }
        String pack = text(node, "/countryPack", "countryPack", true);
        RulesetPurpose purpose = null;
        String purposeText = text(node, "/purpose", "purpose", true);
        if (purposeText != null) {
            try {
                purpose = RulesetPurpose.valueOf(purposeText);
            } catch (IllegalArgumentException e) {
                error("/purpose", "unknown purpose " + purposeText);
            }
        }
        List<Rule> rules = new ArrayList<>();
        JsonNode list = node.get("rules");
        if (list == null || !list.isArray()) {
            error("/rules", "rules must be an array");
        } else {
            Set<String> ids = new HashSet<>();
            for (int i = 0; i < list.size(); i++) {
                Rule rule = rule(list.get(i), "/rules/" + i);
                ruleId = null;
                if (rule != null) {
                    if (!ids.add(rule.id())) {
                        error("/rules/" + i + "/id", "duplicate rule id " + rule.id());
                    }
                    rules.add(rule);
                }
            }
        }
        if (code == null || purpose == null) {
            return null;
        }
        return new RulesetDef(format, code, pack, purpose, rules);
    }

    private Rule rule(JsonNode node, String at) {
        if (node == null || !node.isObject()) {
            error(at, "a rule is a JSON object");
            return null;
        }
        String id = text(node, at + "/id", "id", true);
        ruleId = id;
        String event = text(node, at + "/event", "event", true);
        if (event != null && !BusinessEventTypes.ALL.contains(event)) {
            error(at + "/event", "unknown event type " + event);
        }
        Condition when = node.has("when") ? condition(node.get("when"), at + "/when") : new Condition.Always();
        if (node.has("reverse")) {
            members(node, at, REVERSE_RULE);
            JsonNode reverse = node.get("reverse");
            if (reverse == null || !reverse.isObject()) {
                error(at + "/reverse", "reverse must be an object");
                return null;
            }
            members(reverse, at + "/reverse", Set.of("eventKey", "description"));
            Template key = template(reverse, at + "/reverse/eventKey", "eventKey", true);
            Template description = template(reverse, at + "/reverse/description", "description", true);
            if (id == null || event == null || when == null || key == null || description == null) {
                return null;
            }
            return new Rule.ReverseRule(id, event, when, key, description);
        }
        members(node, at, LINE_RULE);
        Template description = template(node, at + "/description", "description", true);
        List<LineTemplate> lines = new ArrayList<>();
        JsonNode list = node.get("lines");
        if (list == null || !list.isArray() || list.isEmpty()) {
            error(at + "/lines", "lines must be a non-empty array");
        } else {
            for (int i = 0; i < list.size(); i++) {
                LineTemplate line = line(list.get(i), at + "/lines/" + i);
                if (line != null) {
                    lines.add(line);
                }
            }
        }
        app.mizan.ledger.JournalKind journalKind = app.mizan.ledger.JournalKind.RULE;
        if (node.has("journalKind")) {
            String k = text(node, at + "/journalKind", "journalKind", true);
            if ("ADJUSTMENT".equals(k)) {
                journalKind = app.mizan.ledger.JournalKind.ADJUSTMENT;
            } else if (k != null && !"RULE".equals(k)) {
                error(at + "/journalKind", "journalKind is RULE or ADJUSTMENT");
            }
        }
        if (id == null || event == null || when == null || description == null) {
            return null;
        }
        return new Rule.LineRule(id, event, when, description, lines, journalKind);
    }

    private LineTemplate line(JsonNode node, String at) {
        if (node == null || !node.isObject()) {
            error(at, "a line template is a JSON object");
            return null;
        }
        members(node, at, LINE);
        ForEach forEach = null;
        if (node.has("forEach")) {
            String text = text(node, at + "/forEach", "forEach", true);
            if (text != null) {
                try {
                    forEach = ForEach.parse(text);
                } catch (IllegalArgumentException e) {
                    error(at + "/forEach", e.getMessage());
                }
            }
        }
        Condition when = node.has("when") ? condition(node.get("when"), at + "/when") : new Condition.Always();
        AccountExpr account = account(node.get("account"), at + "/account");
        AmountExpr amount = amount(node.get("amount"), at + "/amount");
        boolean carrying = node.has("functionalAmount") && node.get("functionalAmount").isString()
                && "CARRYING".equals(node.get("functionalAmount").stringValue());
        AmountExpr functional = node.has("functionalAmount") && !carrying
                ? amount(node.get("functionalAmount"), at + "/functionalAmount") : null;
        ValueExpr currency = node.has("currency") ? value(node.get("currency"), at + "/currency") : null;
        KeyExpr key = node.has("key") ? key(node.get("key"), at + "/key") : new KeyExpr.NoKey();
        LineTemplate.Overflow overflow = null;
        if (node.has("overflow")) {
            JsonNode o = node.get("overflow");
            if (o == null || !o.isObject()) {
                error(at + "/overflow", "overflow must be an object");
            } else {
                members(o, at + "/overflow", Set.of("account", "key"));
                AccountExpr oa = account(o.get("account"), at + "/overflow/account");
                KeyExpr ok = o.has("key") ? key(o.get("key"), at + "/overflow/key") : new KeyExpr.NoKey();
                if (oa != null && ok != null) {
                    overflow = new LineTemplate.Overflow(oa, ok);
                }
            }
            if (key instanceof KeyExpr.NoKey) {
                error(at + "/overflow", "an overflow needs a key on the line");
            }
        }
        ValueExpr party = node.has("party") ? value(node.get("party"), at + "/party") : null;
        ValueExpr opened = node.has("itemOpenedOn") ? value(node.get("itemOpenedOn"), at + "/itemOpenedOn") : null;
        ValueExpr taxCode = node.has("taxCode") ? value(node.get("taxCode"), at + "/taxCode") : null;
        Template memo = node.has("memo") ? template(node, at + "/memo", "memo", true) : null;
        LineTemplate.TaxTag tax = null;
        if (node.has("tax")) {
            JsonNode t = node.get("tax");
            if (t == null || !t.isObject()) {
                error(at + "/tax", "tax must be an object {role, key}");
            } else {
                members(t, at + "/tax", Set.of("role", "key"));
                String role = text(t, at + "/tax/role", "role", true);
                if (role != null && !role.equals("BASE") && !role.equals("TAX")) {
                    error(at + "/tax/role", "role is BASE or TAX");
                    role = null;
                }
                ValueExpr tk = t.has("key") ? value(t.get("key"), at + "/tax/key") : null;
                if (tk == null) {
                    error(at + "/tax/key", "a tax tag needs a key");
                }
                if (role != null && tk != null) {
                    tax = new LineTemplate.TaxTag(role, tk);
                }
            }
            if (taxCode == null) {
                error(at + "/tax", "a tax tag needs taxCode");
            }
        }
        if (carrying && key instanceof KeyExpr.NoKey) {
            error(at + "/functionalAmount", "CARRYING needs a key on the line");
        }
        LineKind kind = LineKind.NORMAL;
        if (node.has("kind")) {
            String k = text(node, at + "/kind", "kind", true);
            if (k != null) {
                try {
                    kind = LineKind.valueOf(k);
                } catch (IllegalArgumentException e) {
                    error(at + "/kind", "unknown line kind " + k);
                }
            }
        }
        boolean aggregate = false;
        if (node.has("aggregate")) {
            JsonNode a = node.get("aggregate");
            if (a == null || !a.isBoolean()) {
                error(at + "/aggregate", "aggregate must be a boolean");
            } else {
                aggregate = a.booleanValue();
            }
        }
        if (when == null || account == null || amount == null || key == null) {
            return null;
        }
        return new LineTemplate(forEach, when, account, amount, functional, currency, key, overflow, party, opened,
                taxCode, memo, kind, aggregate, tax, carrying);
    }

    private AccountExpr account(JsonNode node, String at) {
        if (node == null || !node.isObject() || node.size() != 1) {
            error(at, "account must be an object with one of systemKey, code, id, keyOf, systemKeyPath");
            return null;
        }
        Map.Entry<String, JsonNode> entry = node.properties().iterator().next();
        String name = entry.getKey();
        JsonNode value = entry.getValue();
        if (name.equals("keyOf")) {
            KeyExpr key = key(value, at + "/keyOf");
            return key == null ? null : new AccountExpr.KeyOf(key);
        }
        if (value == null || !value.isString()) {
            error(at + "/" + name, "must be a string");
            return null;
        }
        String text = value.stringValue();
        try {
            return switch (name) {
                case "systemKey" -> {
                    Template t = Template.parse(text);
                    if (t.isConstant()) {
                        checkSystemKey(text, at + "/systemKey");
                        yield new AccountExpr.SystemKey(text);
                    }
                    checkSystemKeyPrefix(t.literalPrefix(), at + "/systemKey");
                    yield new AccountExpr.SystemKeyTemplate(t);
                }
                case "code" -> new AccountExpr.Code(Template.parse(text));
                case "id" -> new AccountExpr.Id(Template.parse(text));
                case "systemKeyPath" -> new AccountExpr.SystemKeyPath(Path.parse(text));
                default -> {
                    error(at, "unknown account kind " + name);
                    yield null;
                }
            };
        } catch (IllegalArgumentException e) {
            error(at + "/" + name, e.getMessage());
            return null;
        }
    }

    private void checkSystemKey(String key, String at) {
        if (!key.matches("^[A-Z][A-Z0-9_]*$")) {
            error(at, "invalid system key " + key);
        } else if (knownSystemKeys != null && !knownSystemKeys.contains(key)) {
            error(at, "system key " + key + " is not in the chart");
        }
    }

    private void checkSystemKeyPrefix(String prefix, String at) {
        if (knownSystemKeys != null && knownSystemKeys.stream().noneMatch(k -> k.startsWith(prefix))) {
            error(at, "no system key of the chart starts with " + prefix);
        }
    }

    private KeyExpr key(JsonNode node, String at) {
        if (node == null || node.isNull()) {
            return new KeyExpr.NoKey();
        }
        if (node.isString()) {
            try {
                Template t = Template.parse(node.stringValue());
                String prefix = t.literalPrefix();
                int colon = prefix.indexOf(':');
                if (colon < 1 || !KEY_PREFIXES.contains(prefix.substring(0, colon))) {
                    error(at, "a key template starts with a known prefix and ':' (" + KEY_PREFIXES + ")");
                    return null;
                }
                return new KeyExpr.KeyTemplate(t);
            } catch (IllegalArgumentException e) {
                error(at, e.getMessage());
                return null;
            }
        }
        if (node.isObject() && node.size() == 1 && node.has("path") && node.get("path").isString()) {
            try {
                return new KeyExpr.KeyPath(Path.parse(node.get("path").stringValue()));
            } catch (IllegalArgumentException e) {
                error(at + "/path", e.getMessage());
                return null;
            }
        }
        error(at, "key must be a template string or {\"path\": ...}");
        return null;
    }

    private ValueExpr value(JsonNode node, String at) {
        if (node == null) {
            error(at, "missing value");
            return null;
        }
        try {
            if (node.isString()) {
                Template t = Template.parse(node.stringValue());
                return t.isConstant() ? new ValueExpr.ConstValue(node.stringValue()) : new ValueExpr.TemplateValue(t);
            }
            if (node.isObject() && node.size() == 1) {
                if (node.has("path") && node.get("path").isString()) {
                    return new ValueExpr.PathValue(Path.parse(node.get("path").stringValue()));
                }
                if (node.has("const")) {
                    JsonNode c = node.get("const");
                    if (c.isNull()) {
                        return new ValueExpr.ConstValue(null);
                    }
                    if (c.isString() || c.isNumber() || c.isBoolean()) {
                        return new ValueExpr.ConstValue(c.asString());
                    }
                }
            }
        } catch (IllegalArgumentException e) {
            error(at, e.getMessage());
            return null;
        }
        error(at, "a value is a template string, {\"path\": ...} or {\"const\": ...}");
        return null;
    }

    private AmountExpr amount(JsonNode node, String at) {
        if (node == null || !node.isObject() || node.size() != 1) {
            error(at, "an amount is an object with one of path, const, neg, add, sum, max0, min0");
            return null;
        }
        Map.Entry<String, JsonNode> entry = node.properties().iterator().next();
        String name = entry.getKey();
        JsonNode v = entry.getValue();
        String here = at + "/" + name;
        switch (name) {
            case "path" -> {
                if (!v.isString()) {
                    error(here, "must be a string");
                    return null;
                }
                try {
                    return new AmountExpr.PathAmount(Path.parse(v.stringValue()));
                } catch (IllegalArgumentException e) {
                    error(here, e.getMessage());
                    return null;
                }
            }
            case "const" -> {
                if (!v.isIntegralNumber() || !v.canConvertToLong()) {
                    error(here, "must be an integral number");
                    return null;
                }
                return new AmountExpr.ConstAmount(v.longValue());
            }
            case "signed" -> {
                if (!v.isObject()) {
                    error(here, "must be an object {amount, side}");
                    return null;
                }
                members(v, here, Set.of("amount", "side"));
                AmountExpr a = amount(v.get("amount"), here + "/amount");
                ValueExpr side = v.has("side") ? value(v.get("side"), here + "/side") : null;
                if (side == null) {
                    error(here + "/side", "side is required");
                }
                if (side instanceof ValueExpr.ConstValue c && !"DEBIT".equals(c.value()) && !"CREDIT".equals(c.value())) {
                    error(here + "/side", "side is DEBIT or CREDIT");
                }
                return a == null || side == null ? null : new AmountExpr.Signed(a, side);
            }
            case "neg", "max0", "min0" -> {
                AmountExpr of = amount(v, here);
                if (of == null) {
                    return null;
                }
                return switch (name) {
                    case "neg" -> new AmountExpr.Neg(of);
                    case "max0" -> new AmountExpr.Max0(of);
                    default -> new AmountExpr.Min0(of);
                };
            }
            case "add" -> {
                if (!v.isArray() || v.isEmpty()) {
                    error(here, "must be a non-empty array");
                    return null;
                }
                List<AmountExpr> terms = new ArrayList<>();
                for (int i = 0; i < v.size(); i++) {
                    AmountExpr t = amount(v.get(i), here + "/" + i);
                    if (t == null) {
                        return null;
                    }
                    terms.add(t);
                }
                return new AmountExpr.Add(terms);
            }
            case "sum" -> {
                if (!v.isObject()) {
                    error(here, "must be an object {over, of}");
                    return null;
                }
                members(v, here, Set.of("over", "of"));
                String over = text(v, here + "/over", "over", true);
                AmountExpr of = amount(v.get("of"), here + "/of");
                if (over == null || of == null) {
                    return null;
                }
                try {
                    return new AmountExpr.Sum(ForEach.parse(over), of);
                } catch (IllegalArgumentException e) {
                    error(here + "/over", e.getMessage());
                    return null;
                }
            }
            default -> {
                error(at, "unknown amount operator " + name);
                return null;
            }
        }
    }

    private Condition condition(JsonNode node, String at) {
        if (node == null || !node.isObject() || node.size() != 1) {
            error(at, "a condition is an object with one operator");
            return null;
        }
        Map.Entry<String, JsonNode> entry = node.properties().iterator().next();
        String op = entry.getKey();
        JsonNode v = entry.getValue();
        String here = at + "/" + op;
        switch (op) {
            case "gt", "lt", "ge", "le" -> {
                if (!v.isArray() || v.size() != 2) {
                    error(here, "needs two amounts");
                    return null;
                }
                AmountExpr l = amount(v.get(0), here + "/0");
                AmountExpr r = amount(v.get(1), here + "/1");
                return l == null || r == null ? null
                        : new Condition.Compare(Condition.Op.valueOf(op.toUpperCase(Locale.ROOT)), l, r);
            }
            case "eq", "ne" -> {
                if (!v.isArray() || v.size() != 2) {
                    error(here, "needs two values");
                    return null;
                }
                ValueExpr l = value(v.get(0), here + "/0");
                ValueExpr r = value(v.get(1), here + "/1");
                return l == null || r == null ? null : new Condition.Equals(l, r, op.equals("ne"));
            }
            case "exists" -> {
                if (!v.isString()) {
                    error(here, "must be a path string");
                    return null;
                }
                try {
                    return new Condition.Exists(Path.parse(v.stringValue()));
                } catch (IllegalArgumentException e) {
                    error(here, e.getMessage());
                    return null;
                }
            }
            case "in" -> {
                if (!v.isArray() || v.size() != 2 || !v.get(1).isArray()) {
                    error(here, "needs [value, [constants]]");
                    return null;
                }
                ValueExpr value = value(v.get(0), here + "/0");
                List<String> values = new ArrayList<>();
                for (JsonNode c : v.get(1)) {
                    values.add(c.isNull() ? null : c.asString());
                }
                return value == null ? null : new Condition.In(value, values);
            }
            case "and", "or" -> {
                if (!v.isArray() || v.isEmpty()) {
                    error(here, "needs a non-empty array");
                    return null;
                }
                List<Condition> parts = new ArrayList<>();
                for (int i = 0; i < v.size(); i++) {
                    Condition c = condition(v.get(i), here + "/" + i);
                    if (c == null) {
                        return null;
                    }
                    parts.add(c);
                }
                return op.equals("and") ? new Condition.And(parts) : new Condition.Or(parts);
            }
            case "not" -> {
                Condition c = condition(v, here);
                return c == null ? null : new Condition.Not(c);
            }
            default -> {
                error(at, "unknown condition operator " + op);
                return null;
            }
        }
    }

    private Template template(JsonNode parent, String at, String name, boolean required) {
        String text = text(parent, at, name, required);
        if (text == null) {
            return null;
        }
        try {
            return Template.parse(text);
        } catch (IllegalArgumentException e) {
            error(at, e.getMessage());
            return null;
        }
    }

    private String text(JsonNode parent, String at, String name, boolean required) {
        JsonNode v = parent.get(name);
        if (v == null || v.isNull()) {
            if (required) {
                error(at, "missing member " + name);
            }
            return null;
        }
        if (!v.isString()) {
            error(at, name + " must be a string");
            return null;
        }
        return v.stringValue();
    }

    private long integral(JsonNode parent, String at, String name, boolean required, long fallback) {
        JsonNode v = parent.get(name);
        if (v == null || v.isNull()) {
            if (required) {
                error(at, "missing member " + name);
            }
            return fallback;
        }
        if (!v.isIntegralNumber()) {
            error(at, name + " must be an integral number");
            return fallback;
        }
        return v.longValue();
    }

    private void members(JsonNode node, String at, Set<String> allowed) {
        for (String name : node.propertyNames()) {
            if (!allowed.contains(name)) {
                error(at + "/" + name, "unknown member " + name);
            }
        }
    }

    private void error(String pointer, String message) {
        errors.add(new ParseError(ruleId, pointer, message));
    }
}
