package app.mizan.treasury.web;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * E1 {@code CashPositionDto} (r2c 6.2): one row per money account of the entity and the group cash panel. Members of
 * the contracts phase are kept: {@code totalMinor} = {@code totalBookMinor}; {@code inTransit} and
 * {@code expectations} stay empty (the forecast carries them).
 */
public record CashPosition(
        LocalDate asOf,
        String currency,
        long totalMinor,
        List<Account> accounts,
        List<JsonNode> inTransit,
        List<JsonNode> expectations,
        UUID entityId,
        String entityCode,
        long totalBookMinor,
        Group group) {

    @io.swagger.v3.oas.annotations.media.Schema(name = "CashPositionAccount")
    public record Account(UUID moneyAccountId, String code, String name, String kind, String bankName,
            String ledgerAccountCode, String currency, long bookMinor, Long bankClosingMinor,
            LocalDate bankStatementEnd, long unmatchedCount, long unmatchedMinor, Long differenceMinor) {
    }

    /** The group cash tile: entities added at the latest recorded SPOT rate, no eliminations (D29). */
    @io.swagger.v3.oas.annotations.media.Schema(name = "CashPositionGroup")
    public record Group(String currency, Long totalMinor, String eliminations, List<GroupEntity> entities,
            List<String> missingRates) {
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "CashPositionGroupEntity")
    public record GroupEntity(UUID entityId, String code, String name, String currency, long cashMinor,
            BigDecimal rate, LocalDate rateDate, String rateSource, Long convertedMinor, boolean primary) {
    }
}
