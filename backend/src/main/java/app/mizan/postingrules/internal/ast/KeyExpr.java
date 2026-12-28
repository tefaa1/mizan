package app.mizan.postingrules.internal.ast;

import java.util.Objects;

/** The open-item key of a line. */
public sealed interface KeyExpr {

    /** {@code "SHIPMENT:{awb}"}. */
    record KeyTemplate(Template template) implements KeyExpr {

        public KeyTemplate {
            Objects.requireNonNull(template, "template");
        }
    }

    /** {@code {"path": "openItemKey"}}: a key given by the payload (null = no key). */
    record KeyPath(Path path) implements KeyExpr {

        public KeyPath {
            Objects.requireNonNull(path, "path");
        }
    }

    /** No key. */
    record NoKey() implements KeyExpr {
    }
}
