package app.mizan.banking.internal;

import app.mizan.banking.BankLineCategorized;
import app.mizan.banking.BankLineCategory;
import app.mizan.banking.MoneyAccountView;
import app.mizan.platform.web.DomainException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** Builds the {@link BankLineCategorized} payload of a categorized line, resolving rule coding (r2a 2.7, 4.2). */
@Component
class LineCoding {

    private final JdbcClient jdbc;

    LineCoding(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    BankLineCategorized payload(MoneyAccountView account, BankLineRow line, BankLineCategory category,
            String reference, JsonNode ruleCoding) {
        return switch (category) {
            case CODED -> new BankLineCategorized(line.id(), account.id(), account.ledgerAccountId(), line.valueDate(),
                    line.amountMinor(), account.currency(), category, reference,
                    fromRule(account.entityId(), line.amountMinor(), ruleCoding), null, null, null, null);
            case CARD_SETTLEMENT -> {
                UUID[] card = moneyAccount(account.entityId(), ruleCoding.get("moneyAccountCode").asString(), "CARD");
                yield new BankLineCategorized(line.id(), account.id(), account.ledgerAccountId(), line.valueDate(),
                        line.amountMinor(), account.currency(), category, reference, null, card[0], card[1], null,
                        null);
            }
            case CASH_WITHDRAWAL -> {
                UUID[] box = moneyAccount(account.entityId(), ruleCoding.get("moneyAccountCode").asString(),
                        "CASH_BOX");
                yield new BankLineCategorized(line.id(), account.id(), account.ledgerAccountId(), line.valueDate(),
                        line.amountMinor(), account.currency(), category, reference, null, null, null, box[0],
                        box[1]);
            }
            default -> new BankLineCategorized(line.id(), account.id(), account.ledgerAccountId(), line.valueDate(),
                    line.amountMinor(), account.currency(), category, reference);
        };
    }

    /** The coding of a one-line CODED rule for the whole (absolute) amount. */
    BankLineCategorized.Coding fromRule(UUID entityId, long amountMinor, JsonNode coding) {
        JsonNode l = coding.get("lines").get(0);
        long gross = Math.abs(amountMinor);
        int rate = l.path("vatRateBp").asInt(0);
        String treatment = l.hasNonNull("vatTreatment") ? l.get("vatTreatment").asString() : "NONE";
        long vat = rate == 0 || "NONE".equals(treatment) ? 0 : BigDecimal.valueOf(gross).multiply(BigDecimal.valueOf(rate))
                .divide(BigDecimal.valueOf(10_000L + rate), 0, RoundingMode.HALF_UP).longValueExact();
        Object[] acc = account(entityId, l);
        return new BankLineCategorized.Coding(List.of(new BankLineCategorized.CodingLine((UUID) acc[0],
                (String) acc[1], gross - vat, vat, l.hasNonNull("taxCode") ? l.get("taxCode").asString() : null,
                treatment, l.hasNonNull("costCenter") ? l.get("costCenter").asString() : null)), null, null);
    }

    /** {id, code} of the postable, non-control account the coding line names. */
    Object[] account(UUID entityId, JsonNode line) {
        String where;
        Object value;
        if (line.hasNonNull("accountId")) {
            where = "a.id = cast(:v as uuid)";
            value = line.get("accountId").asString();
        } else if (line.hasNonNull("accountCode")) {
            where = "a.code = :v";
            value = line.get("accountCode").asString();
        } else {
            where = "a.system_key = :v";
            value = line.get("accountKey").asString();
        }
        return account(entityId, where, value);
    }

    Object[] account(UUID entityId, UUID accountId) {
        return account(entityId, "a.id = cast(:v as uuid)", accountId.toString());
    }

    private Object[] account(UUID entityId, String where, Object value) {
        return jdbc.sql("select a.id, a.code from ledger.v_account a where a.entity_id = :e and " + where
                        + " and a.is_postable and a.is_active and not a.is_control")
                .param("e", entityId).param("v", value)
                .query((rs, n) -> new Object[] {rs.getObject("id", UUID.class), rs.getString("code")})
                .optional()
                .orElseThrow(() -> new DomainException("account_not_postable", "The coding account " + value
                        + " is not a postable, active, non-control account of the entity.",
                        HttpStatus.UNPROCESSABLE_ENTITY));
    }

    /** {id, ledgerAccountId} of the entity's ACTIVE money account of {@code kind} with that code. */
    UUID[] moneyAccount(UUID entityId, String code, String kind) {
        return jdbc.sql("""
                        select id, ledger_account_id from banking.money_account
                        where entity_id = :e and code = :code and kind = :kind and state = 'ACTIVE'
                        """)
                .param("e", entityId).param("code", code).param("kind", kind)
                .query((rs, n) -> new UUID[] {rs.getObject("id", UUID.class),
                        rs.getObject("ledger_account_id", UUID.class)})
                .optional()
                .orElseThrow(() -> new DomainException("money_account_not_found", "No ACTIVE " + kind
                        + " account " + code + " in this entity.", HttpStatus.UNPROCESSABLE_ENTITY));
    }

    UUID[] moneyAccount(UUID entityId, UUID id, String kind) {
        String code = jdbc.sql("select code from banking.money_account where id = :id and entity_id = :e")
                .param("id", id).param("e", entityId).query(String.class).optional()
                .orElseThrow(() -> new DomainException("money_account_not_found", "No such " + kind + " account.",
                        HttpStatus.UNPROCESSABLE_ENTITY));
        return moneyAccount(entityId, code, kind);
    }
}
