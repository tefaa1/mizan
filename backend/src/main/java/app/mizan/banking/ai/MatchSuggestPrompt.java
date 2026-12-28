package app.mizan.banking.ai;

import app.mizan.ai.AiHashes;
import app.mizan.ai.AiPrompt;
import app.mizan.ai.AiUseCase;
import app.mizan.banking.internal.SuggestionPort.Item;
import app.mizan.platform.money.Money;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/**
 * The prompt of {@code match-suggest}: a byte-stable prefix from {@code ai-prompts/match-suggest/v1} and the masked batch as
 * canonical JSON with handles instead of ids. The JSON's hash is the scenario key, so it holds nothing tenant-specific.
 */
final class MatchSuggestPrompt {

    private static final String SYSTEM = resource("system.md");
    private static final String FEW_SHOTS = resource("fewshots.json");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    static final String VERSION = AiHashes.promptVersion(AiUseCase.MATCH_SUGGEST, 1, SYSTEM, FEW_SHOTS);

    private MatchSuggestPrompt() {
    }

    static AiPrompt build(Leftovers batch) {
        return new AiPrompt(SYSTEM, List.of(FEW_SHOTS), userContent(batch), batch.references());
    }

    static String scenarioKey(AiPrompt prompt) {
        return AiHashes.scenarioKey(prompt.userContent());
    }

    static String userContent(Leftovers batch) {
        long tolerance = 0;
        List<Map<String, Object>> lines = new ArrayList<>();
        Map<String, Object> membership = new LinkedHashMap<>();
        for (Leftovers.Leftover l : batch.lines()) {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("handle", l.handle());
            line.put("bookingDate", l.line().bookingDate().toString());
            line.put("valueDate", l.line().valueDate().toString());
            line.put("amount", major(l.line().amountMinor(), batch.currency()));
            line.put("narration", l.maskedNarration());
            line.put("moneyAccount", l.line().moneyAccount());
            lines.add(line);
            membership.put(l.handle(), batch.membership(l));
            for (Item item : l.ranked()) {
                tolerance = Math.max(tolerance, batch.tolerance(l.line(), item));
            }
        }
        List<Map<String, Object>> candidates = new ArrayList<>();
        batch.candidates().forEach((handle, item) -> {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("handle", handle);
            c.put("providerCode", item.providerCode());
            c.put("providerNameEn", item.nameEn());
            c.put("providerNameAr", item.nameAr());
            c.put("aliases", item.aliases());
            c.put("statementRef", item.statementRef());
            c.put("periodStart", date(item.periodStart()));
            c.put("periodEnd", date(item.periodEnd()));
            c.put("statementDate", date(item.statementDate()));
            c.put("available", major(item.availableMinor(), batch.currency()));
            candidates.add(c);
        });
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("currency", batch.currency());
        content.put("tolerance", major(tolerance, batch.currency()));
        content.put("leftovers", lines);
        content.put("candidates", candidates);
        content.put("membership", membership);
        return JSON.writeValueAsString(content);
    }

    private static String date(LocalDate date) {
        return date == null ? "" : date.toString();
    }

    private static String major(long minor, String currency) {
        return Money.of(minor, currency).toMajor().toPlainString();
    }

    /** Line endings are normalized: a checkout must not change the prompt version. */
    private static String resource(String name) {
        try (InputStream in = MatchSuggestPrompt.class.getResourceAsStream("/ai-prompts/match-suggest/v1/" + name)) {
            if (in == null) {
                throw new IllegalStateException("Missing prompt resource " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
