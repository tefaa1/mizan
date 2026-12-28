package app.mizan.postingrules.internal.ast;

import java.util.Objects;

/** A text value (party ids, dates, tax codes, currencies). */
public sealed interface ValueExpr {

    /** {@code {"path": "providerPartyId"}} (missing or null = null). */
    record PathValue(Path path) implements ValueExpr {

        public PathValue {
            Objects.requireNonNull(path, "path");
        }
    }

    /** {@code {"const": "EG-VAT-14-PEND"}}. */
    record ConstValue(String value) implements ValueExpr {
    }

    /** A template string. */
    record TemplateValue(Template template) implements ValueExpr {

        public TemplateValue {
            Objects.requireNonNull(template, "template");
        }
    }
}
