package app.mizan.profitability.internal;

import app.mizan.platform.money.Allocation;
import app.mizan.profitability.internal.MarginModel.AdShare;
import app.mizan.profitability.internal.MarginModel.OrderInput;
import app.mizan.profitability.internal.MarginModel.Row;
import app.mizan.profitability.internal.MarginModel.Source;
import app.mizan.profitability.internal.MarginStore.Day;
import app.mizan.profitability.internal.MarginStore.MarketKey;
import app.mizan.profitability.internal.MarginStore.OrderDay;
import app.mizan.profitability.internal.MarginStore.PostedEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Maintains {@code profit.order_margin} (docs/spec/r2c.md 5.1, 5.2). The unit of work is one order key: its rows are
 * always recomputed from the sources and rewritten together, so any sequence of jobs ends equal to a rebuild.
 */
@Service
public class MarginService {

    private final MarginStore store;
    private final JsonMapper json;
    private final Clock clock = Clock.systemUTC();

    MarginService(MarginStore store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    /** {@code profitability.orders-changed}: the orders, plus every order of a day whose ad spend they share. */
    @Transactional
    public void ordersChanged(UUID entity, Collection<UUID> orderIds) {
        Set<UUID> orders = new TreeSet<>(Comparator.comparing(UUID::toString));
        orders.addAll(orderIds);
        Set<Day> days = new LinkedHashSet<>();
        for (UUID id : orderIds) {
            store.orderDay(entity, id).ifPresent(d -> {
                Day day = new Day(d.channel(), d.orderedOn());
                if (!store.spendLines(entity, day).isEmpty()) {
                    days.add(day);
                }
            });
        }
        recompute(entity, orders, days);
    }

    /** {@code profitability.process-ad-spend}: every (channel, day) the statement touches. */
    @Transactional
    public void adSpendPublished(UUID entity, UUID statementId) {
        recompute(entity, Set.of(), new LinkedHashSet<>(store.spendDaysOfStatement(statementId)));
    }

    /**
     * {@code profitability.statement-posted}: the charge view counts a statement from POSTED on, and that move comes
     * after the events of the statement posted, so {@link #eventsPosted} alone can still see the estimates.
     */
    @Transactional
    public void statementPosted(UUID entity, UUID statementId) {
        ordersChanged(entity, new LinkedHashSet<>(store.ordersOfStatement(entity, statementId)));
        store.marketKeys(entity, "c.statement_id = :v", statementId, null).stream().distinct()
                .sorted(Comparator.comparing(MarketKey::orderKey)).forEach(k -> recomputeMarket(entity, k));
    }

    /** {@code profitability.rebuild}: every order and ad-spend day in range, and the marketplace orders. */
    @Transactional
    public void rebuild(UUID entity, LocalDate from, LocalDate to) {
        recompute(entity, store.ordersInRange(entity, from, to),
                new LinkedHashSet<>(store.spendDaysInRange(entity, from, to)));
        for (MarketKey key : store.marketKeys(entity, "c.document_date between :v and :w", from, to)) {
            recomputeMarket(entity, key);
        }
    }

    /** {@code profitability.events-posted}: resolves the affected order keys (5.1 step 1) and recomputes them. */
    @Transactional
    public void eventsPosted(UUID entity, Collection<UUID> eventIds) {
        Set<UUID> orders = new LinkedHashSet<>();
        Set<String> awbs = new LinkedHashSet<>();
        Set<UUID> shipments = new LinkedHashSet<>();
        List<MarketKey> markets = new ArrayList<>();
        for (PostedEvent e : store.events(eventIds)) {
            JsonNode payload = e.payload() == null ? json.createObjectNode() : json.readTree(e.payload());
            scan(payload, orders, awbs, shipments);
            UUID statement = OrderMarginCalculator.uuid(payload.path("statementId"));
            if (statement != null) {
                orders.addAll(store.ordersOfStatement(entity, statement));
                markets.addAll(store.marketKeys(entity, "c.statement_id = :v", statement, null));
            }
            if ("MarketplaceStatementVerified".equals(e.eventType()) && e.sourceId() != null) {
                markets.addAll(store.marketKeys(entity, "c.statement_id = :v", e.sourceId(), null));
            }
        }
        orders.addAll(store.ordersOfAwbs(entity, awbs));
        orders.addAll(store.ordersOfShipments(entity, shipments));
        orders.remove(null);
        ordersChanged(entity, orders);
        markets.stream().distinct().sorted(Comparator.comparing(MarketKey::orderKey))
                .forEach(k -> recomputeMarket(entity, k));
    }

    /** Collects every {@code orderId}, {@code awb} and {@code shipmentId} member of a payload, at any depth. */
    static void scan(JsonNode node, Set<UUID> orders, Set<String> awbs, Set<UUID> shipments) {
        if (node.isArray()) {
            node.forEach(n -> scan(n, orders, awbs, shipments));
        } else if (node.isObject()) {
            for (var entry : node.properties()) {
                JsonNode v = entry.getValue();
                switch (entry.getKey()) {
                    case "orderId" -> {
                        UUID id = OrderMarginCalculator.uuid(v);
                        if (id != null) {
                            orders.add(id);
                        }
                    }
                    case "awb" -> {
                        if (v.isString()) {
                            awbs.add(v.asString());
                        }
                    }
                    case "shipmentId" -> {
                        UUID id = OrderMarginCalculator.uuid(v);
                        if (id != null) {
                            shipments.add(id);
                        }
                    }
                    default -> scan(v, orders, awbs, shipments);
                }
            }
        }
    }

    private void recompute(UUID entity, Collection<UUID> orderIds, Set<Day> days) {
        Instant now = clock.instant();
        Set<UUID> orders = new TreeSet<>(Comparator.comparing(UUID::toString));
        orders.addAll(orderIds);
        for (Day day : days) {
            store.ordersOfDay(entity, day).forEach(o -> orders.add(o.orderId()));
        }
        for (UUID id : orders) {
            recomputeOrder(entity, id, now);
        }
        for (Day day : days) {
            List<Source> spend = store.spendLines(entity, day);
            long total = spend.stream().mapToLong(Source::amountMinor).sum();
            String key = "UNALLOCATED:" + day.channel() + ":" + day.day();
            List<Row> rows = List.of();
            if (total > 0 && store.ordersOfDay(entity, day).isEmpty()) {
                List<Source> sources = spend.stream()
                        .map(s -> new Source(s.type(), s.ref(), -s.amountMinor())).toList();
                rows = List.of(new Row(key, null, null, "-", null, "AD_SPEND", "ALLOCATED", -total,
                        store.functionalCurrency(entity), OrderMarginCalculator.channel(day.channel()), null, null,
                        "COD", "COD", null, "PENDING", day.day(), null, 0, 0, sources));
            }
            store.replace(entity, key, rows, now);
        }
    }

    private void recomputeOrder(UUID entity, UUID orderId, Instant now) {
        OrderInput input = store.loadOrder(entity, orderId).orElse(null);
        String key = "ORDER:" + orderId;
        if (input == null) {
            store.replace(entity, key, List.of(), now);
            return;
        }
        if (!input.referenceOnly()) {
            input = withAdShare(entity, input);
        }
        store.replace(entity, key, OrderMarginCalculator.compute(input), now);
    }

    private OrderInput withAdShare(UUID entity, OrderInput o) {
        Day day = new Day(o.channel(), o.orderedOn());
        List<Source> spend = store.spendLines(entity, day);
        long total = spend.stream().mapToLong(Source::amountMinor).sum();
        if (total <= 0) {
            return o;
        }
        List<OrderDay> dayOrders = store.ordersOfDay(entity, day);
        AdShare share = AdSpendAllocator.shareOf(o.orderId(), total, dayOrders.stream().map(OrderDay::orderId).toList(),
                spend);
        return new OrderInput(o.orderId(), o.orderNumber(), o.channel(), o.paymentMethod(), o.paymentInstrument(),
                o.region(), o.orderedOn(), o.status(), o.currency(), o.shippingNetMinor(), false, o.lines(),
                o.shipments(), o.payments(), o.events(), o.charges(), share);
    }

    private void recomputeMarket(UUID entity, MarketKey key) {
        var charges = store.marketCharges(entity, key);
        List<Row> rows = charges.isEmpty() ? List.of()
                : OrderMarginCalculator.computeMarketplace(key.providerCode(), key.providerPartyId(), key.orderRef(),
                        store.functionalCurrency(entity), store.marketOrderDate(entity, key), charges);
        store.replace(entity, key.orderKey(), rows, clock.instant());
    }

    /** Exposed for the allocation helper's callers. */
    static long[] equalShares(long total, int n) {
        long[] ones = new long[n];
        java.util.Arrays.fill(ones, 1);
        return Allocation.largestRemainder(total, ones);
    }
}
