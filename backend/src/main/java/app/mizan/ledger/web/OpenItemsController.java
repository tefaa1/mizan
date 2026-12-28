package app.mizan.ledger.web;

import app.mizan.ledger.OpenItemKeys;
import app.mizan.ledger.Side;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.CursorPage;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Open items of the control accounts (subledgers). docs/spec/ledger.md 13. */
@RestController
@Tag(name = LedgerWeb.TAG, description = LedgerWeb.TAG_DESCRIPTION)
public class OpenItemsController {

    /** Which items a list shows. */
    public enum OpenItemState {
        OPEN,
        CLOSED,
        ALL
    }

    private final JdbcClient jdbc;
    private final EntityContext entities;
    private final AppClock clock;

    OpenItemsController(JdbcClient jdbc, EntityContext entities, AppClock clock) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.clock = clock;
    }

    @GetMapping("/api/open-items")
    @PreAuthorize("hasAuthority('ledger:read')")
    @Operation(summary = "List open items of the current entity, oldest first (cursor paging)",
            description = "accountKey filters by the account's system key, keyPrefix by the key's prefix (SHIPMENT, "
                    + "REMIT, ...); q matches the key; ageBusinessDays counts business days since opened_on.")
    @Transactional(readOnly = true)
    public CursorPage<LedgerOpenItemDto> list(
            @RequestParam(name = "accountId", required = false) UUID accountId,
            @RequestParam(name = "accountKey", required = false) @Pattern(regexp = "^[A-Z][A-Z0-9_]{1,63}$")
            String accountKey,
            @RequestParam(name = "keyPrefix", required = false) @Pattern(regexp = "^[A-Z][A-Z_]{0,31}$")
            String keyPrefix,
            @RequestParam(name = "itemKey", required = false) @Size(max = 200) String itemKey,
            @RequestParam(name = "partyId", required = false) UUID partyId,
            @RequestParam(name = "state", defaultValue = "OPEN") OpenItemState state,
            @RequestParam(name = "openedBefore", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate openedBefore,
            @RequestParam(name = "q", required = false) @Size(max = 200) String q,
            @RequestParam(name = "cursor", required = false) @Size(max = 200) String cursor,
            @RequestParam(name = "limit", defaultValue = LedgerWeb.DEFAULT_LIMIT) @Min(1) @Max(LedgerWeb.MAX_LIMIT)
            int limit) {
        LegalEntity entity = entities.requireEntity();
        LocalDate afterDate = null;
        UUID afterId = null;
        if (cursor != null) {
            List<String> parts = LedgerCursors.decode(cursor, 2);
            try {
                afterDate = LocalDate.parse(parts.get(0));
                afterId = UUID.fromString(parts.get(1));
            } catch (RuntimeException e) {
                throw LedgerCursors.invalid();
            }
        }
        String query = q == null || q.isBlank() ? null : q.strip().toUpperCase();
        List<LedgerOpenItemDto> rows = jdbc.sql("""
                        select o.id, o.account_id, a.code, a.system_key, o.item_key, o.side, o.balance_minor,
                               o.original_minor, o.currency, o.party_id, o.opened_on, o.last_movement_on, o.closed_on,
                               case when o.balance_minor <> 0 and cast(:calendar as uuid) is not null
                                    then platform_business_days_between(cast(:calendar as uuid), o.opened_on,
                                                                        cast(:today as date)) end as age
                        from ledger.open_item o join ledger.account a on a.id = o.account_id
                        where o.entity_id = :entity
                          and (cast(:account as uuid) is null or o.account_id = cast(:account as uuid))
                          and (cast(:accountKey as text) is null or a.system_key = cast(:accountKey as text))
                          and (cast(:prefix as text) is null or o.item_key like cast(:prefix as text) || ':%')
                          and (cast(:itemKey as text) is null or o.item_key = cast(:itemKey as text))
                          and (cast(:party as uuid) is null or o.party_id = cast(:party as uuid))
                          and (:state = 'ALL' or (:state = 'OPEN' and o.balance_minor <> 0)
                               or (:state = 'CLOSED' and o.balance_minor = 0))
                          and (cast(:openedBefore as date) is null or o.opened_on < cast(:openedBefore as date))
                          and (cast(:q as text) is null or strpos(upper(o.item_key), cast(:q as text)) > 0)
                          and (cast(:afterDate as date) is null
                               or (o.opened_on, o.id) > (cast(:afterDate as date), cast(:afterId as uuid)))
                        order by o.opened_on, o.id
                        limit :limit
                        """)
                .param("calendar", entity.calendarId()).param("today", clock.today())
                .param("entity", entity.id()).param("account", accountId).param("accountKey", accountKey)
                .param("prefix", keyPrefix).param("itemKey", itemKey).param("party", partyId).param("state", state.name())
                .param("openedBefore", openedBefore).param("q", query)
                .param("afterDate", afterDate).param("afterId", afterId).param("limit", limit + 1)
                .query((rs, n) -> {
                    String key = rs.getString("item_key");
                    return new LedgerOpenItemDto(rs.getObject("id", UUID.class),
                            rs.getObject("account_id", UUID.class), rs.getString("code"), rs.getString("system_key"),
                            key, OpenItemKeys.prefix(key), Side.valueOf(rs.getString("side")),
                            rs.getLong("balance_minor"), rs.getLong("original_minor"), rs.getString("currency"),
                            rs.getObject("party_id", UUID.class), rs.getObject("opened_on", LocalDate.class),
                            rs.getObject("last_movement_on", LocalDate.class),
                            rs.getObject("closed_on", LocalDate.class), (Integer) rs.getObject("age"));
                })
                .list();
        if (rows.size() <= limit) {
            return CursorPage.last(rows);
        }
        LedgerOpenItemDto last = rows.get(limit - 1);
        return CursorPage.of(rows.subList(0, limit), LedgerCursors.encode(last.openedOn(), last.id()));
    }
}
