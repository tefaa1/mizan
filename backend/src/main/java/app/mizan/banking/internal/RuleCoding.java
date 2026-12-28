package app.mizan.banking.internal;

import app.mizan.banking.BankLineCategory;
import app.mizan.platform.web.DomainException;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The {@code coding} JSON of a bank rule (r2a 2.7): CODED {@code {lines: [{accountKey | accountCode | accountId,
 * amount: "ALL", taxCode?, vatTreatment?, vatRateBp?, costCenter?}]}} (one line); CARD_SETTLEMENT and CASH_WITHDRAWAL
 * {@code {moneyAccountCode}}.
 */
final class RuleCoding {

    static final JsonMapper JSON = JsonMapper.builder().build();

    private RuleCoding() {
    }

    static void validate(BankLineCategory category, JsonNode coding) {
        switch (category) {
            case CODED -> {
                JsonNode lines = coding == null ? null : coding.get("lines");
                if (lines == null || !lines.isArray() || lines.size() != 1) {
                    throw invalid("A CODED rule carries coding.lines with exactly one line.");
                }
                JsonNode line = lines.get(0);
                if (!line.hasNonNull("accountKey") && !line.hasNonNull("accountCode") && !line.hasNonNull("accountId")) {
                    throw invalid("The coding line names accountKey, accountCode or accountId.");
                }
            }
            case CARD_SETTLEMENT, CASH_WITHDRAWAL -> {
                if (coding == null || !coding.hasNonNull("moneyAccountCode")) {
                    throw invalid(category + " rules carry coding.moneyAccountCode.");
                }
            }
            default -> {
                if (coding != null && !coding.isNull()) {
                    throw invalid("Only CODED, CARD_SETTLEMENT and CASH_WITHDRAWAL rules carry coding.");
                }
            }
        }
    }

    static JsonNode parse(String text) {
        return text == null ? null : JSON.readTree(text);
    }

    /** One CODED line to a system account for the whole amount, no VAT. */
    static JsonNode single(String accountKey) {
        ObjectNode coding = JSON.createObjectNode();
        ArrayNode lines = coding.putArray("lines");
        ObjectNode line = lines.addObject();
        line.put("accountKey", accountKey);
        line.put("amount", "ALL");
        line.put("vatTreatment", "NONE");
        return coding;
    }

    private static DomainException invalid(String message) {
        return new DomainException("invalid_bank_rule", message, HttpStatus.UNPROCESSABLE_ENTITY);
    }
}
