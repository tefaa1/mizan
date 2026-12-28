package app.mizan.postingrules.internal.ast;

import java.util.Objects;

/** How a line template names its account. */
public sealed interface AccountExpr {

    /** {@code {"systemKey": "SALES"}}. */
    record SystemKey(String key) implements AccountExpr {

        public SystemKey {
            Objects.requireNonNull(key, "key");
        }
    }

    /** {@code {"systemKey": "COURIER_FEES_{feeType}"}}. */
    record SystemKeyTemplate(Template template) implements AccountExpr {

        public SystemKeyTemplate {
            Objects.requireNonNull(template, "template");
        }
    }

    /** {@code {"code": "{accountCode}"}}: a chart code. */
    record Code(Template template) implements AccountExpr {

        public Code {
            Objects.requireNonNull(template, "template");
        }
    }

    /** {@code {"id": "{ledgerAccountId}"}}: an account id. */
    record Id(Template template) implements AccountExpr {

        public Id {
            Objects.requireNonNull(template, "template");
        }
    }

    /** {@code {"keyOf": KeyExpr}}: the control account of the key's prefix. */
    record KeyOf(KeyExpr key) implements AccountExpr {

        public KeyOf {
            Objects.requireNonNull(key, "key");
        }
    }

    /** {@code {"systemKeyPath": "accountKey"}}: a system key given by the payload. */
    record SystemKeyPath(Path path) implements AccountExpr {

        public SystemKeyPath {
            Objects.requireNonNull(path, "path");
        }
    }
}
