package app.mizan.seed.generator;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import tools.jackson.databind.node.ObjectNode;

/**
 * The generated Sahra Botanicals world: master data, orders, shipments, webhook events, provider statements, bank
 * statements, go-live files and the planted cases. All amounts are EGP minor units; all local date-times are
 * Africa/Cairo wall-clock times. {@link WorldFiles#render(GeneratedWorld)} turns it into the files of
 * docs/spec/generator.md.
 */
public record GeneratedWorld(
        GeneratorConfig config,
        List<Product> products,
        List<Customer> customers,
        List<Order> orders,
        List<Shipment> shipments,
        List<WebhookEvent> webhooks,
        List<ProviderStatement> statements,
        List<BankStatement> bankStatements,
        GoLive goLive,
        List<ClaimResponseLine> claimResponse,
        List<PlantedCase> planted) {

    public GeneratedWorld {
        products = List.copyOf(products);
        customers = List.copyOf(customers);
        orders = List.copyOf(orders);
        shipments = List.copyOf(shipments);
        webhooks = List.copyOf(webhooks);
        statements = List.copyOf(statements);
        bankStatements = List.copyOf(bankStatements);
        claimResponse = List.copyOf(claimResponse);
        planted = List.copyOf(planted);
    }

    // ---------------------------------------------------------------- master data

    public record Product(String sku, String nameEn, String nameAr, String category, long priceMinor,
                          long unitCostMinor, int grams) {
    }

    public record Customer(long id, String firstName, String lastName, String phone, String email,
                           String governorate, String city, String address1) {
        public String name() {
            return firstName + " " + lastName;
        }
    }

    // ---------------------------------------------------------------- orders

    /** One order line. grossMinor = qty x unitPrice - discount (VAT-inclusive); vatMinor = VAT inside the gross. */
    public record OrderLine(long id, String sku, String title, int qty, long unitPriceMinor, long discountMinor,
                            long grossMinor, long vatMinor, long unitCostMinor, int grams) {
        public long netMinor() {
            return grossMinor - vatMinor;
        }
    }

    /**
     * A Shopify-shaped order. {@code initialLines}/{@code initialTotalMinor} are the state of orders/create;
     * {@code lines}/{@code totalMinor} the state after the optional store edit ({@code editedAt}, orders/updated).
     */
    public record Order(long id, int number, String name, LocalDateTime orderedAt, long customerId,
                        List<OrderLine> initialLines, long initialTotalMinor, List<OrderLine> lines, long totalMinor,
                        LocalDateTime editedAt, long shippingMinor, long shippingVatMinor, String discountCode,
                        String discountType, LocalDateTime cancelledAt, String providerCode, boolean referenceOnly,
                        boolean backfilled, String tags, String note) {
        public Order {
            initialLines = List.copyOf(initialLines);
            lines = List.copyOf(lines);
        }

        /** "SB7001": the merchant reference couriers print (the Shopify name without '#'). */
        public String reference() {
            return name.substring(1);
        }

        public long discountMinor() {
            return lines.stream().mapToLong(OrderLine::discountMinor).sum();
        }
    }

    // ---------------------------------------------------------------- shipments

    public record CodChange(int sequence, String source, long oldMinor, long newMinor, LocalDateTime changedAt,
                            boolean beforeOutForDelivery, String reason) {
    }

    public record StatusChange(int sequence, String status, LocalDateTime at) {
    }

    /** A shipment line: deliveredGrossMinor is the part of the gross the customer paid for (partial deliveries). */
    public record ShipmentLine(String sku, int qty, int deliveredQty, long grossMinor, long deliveredGrossMinor,
                               long unitCostMinor) {
    }

    /**
     * A courier shipment. kind is FORWARD, EXCHANGE, RETURN_PICKUP or CASH_COLLECTION; status is the final status
     * (DELIVERED, PARTIALLY_DELIVERED, RETURNED). expectedCodMinor is the last COD value before out-for-delivery.
     * collectedCodMinor is what the courier collected (a RETURN_PICKUP's is minus the refund it paid out; a refused
     * parcel's is the customer refusal fee, usually zero).
     */
    public record Shipment(String awb, long orderId, String orderName, String providerCode, String carrierCode,
                           String kind, String governorate, String city, String zone, int declaredWeightGrams,
                           long initialCodMinor, long expectedCodMinor, List<CodChange> codChanges, String status,
                           String returnReason, long collectedCodMinor, long refusalFeeMinor,
                           LocalDateTime pickedUpAt, LocalDateTime outForDeliveryAt, LocalDateTime finalAt,
                           List<StatusChange> timeline, List<ShipmentLine> lines, List<ShipmentLine> returnedLines,
                           String relatedAwb, boolean referenceOnly, String plantedRole) {
        public Shipment {
            codChanges = List.copyOf(codChanges);
            timeline = List.copyOf(timeline);
            lines = List.copyOf(lines);
            returnedLines = List.copyOf(returnedLines);
        }

        public LocalDate finalOn() {
            return finalAt.toLocalDate();
        }
    }

    // ---------------------------------------------------------------- webhooks

    /** One webhook delivery: connector SHOPIFY_MOCK or COURIER_FEED_MOCK, in replay order (seq from 1). */
    public record WebhookEvent(int seq, String connector, String providerEventId, String topic, Instant occurredAt,
                               ObjectNode body) {
    }

    // ---------------------------------------------------------------- provider statements

    /** One fee on a statement line: type is DELIVERY, COD_COLLECTION, RETURN, REFUSAL, WEIGHT_SURCHARGE or OTHER. */
    public record Fee(String type, long netMinor, long vatMinor) {
    }

    public record StatementLine(int lineNo, String awb, String orderRef, String carrierCode, String kind,
                                String status, String returnReason, LocalDate eventDate, String zone, int weightGrams,
                                long codMinor, List<Fee> fees, String plantedRole) {
        public StatementLine {
            fees = List.copyOf(fees);
        }

        public long fee(String type) {
            return fees.stream().filter(f -> f.type().equals(type)).mapToLong(Fee::netMinor).sum();
        }

        public long feesNetMinor() {
            return fees.stream().mapToLong(Fee::netMinor).sum();
        }

        public long vatMinor() {
            return fees.stream().mapToLong(Fee::vatMinor).sum();
        }

        public long netMinor() {
            return codMinor - feesNetMinor() - vatMinor();
        }
    }

    /**
     * A provider statement. role is SEED_UPLOAD (the seed builder uploads it), TOUR_SAMPLE (a sample file the tour
     * uploads) or HISTORY (rendered for benchmarks, never uploaded).
     */
    public record ProviderStatement(String providerCode, String statementRef, int revision, String layout,
                                    String fileName, String role, LocalDate periodStart, LocalDate periodEnd,
                                    LocalDate statementDate, List<StatementLine> lines) {
        public ProviderStatement {
            lines = List.copyOf(lines);
        }

        public String statementKey() {
            return providerCode + ":" + statementRef;
        }

        public long codMinor() {
            return lines.stream().mapToLong(StatementLine::codMinor).sum();
        }

        public long fee(String type) {
            return lines.stream().mapToLong(l -> l.fee(type)).sum();
        }

        public long feesNetMinor() {
            return lines.stream().mapToLong(StatementLine::feesNetMinor).sum();
        }

        public long vatMinor() {
            return lines.stream().mapToLong(StatementLine::vatMinor).sum();
        }

        public long netMinor() {
            return lines.stream().mapToLong(StatementLine::netMinor).sum();
        }
    }

    // ---------------------------------------------------------------- banks

    /** A bank line: amountMinor is signed (+ credit, - debit); balanceAfterMinor the running balance. */
    public record BankLine(int lineNo, LocalDate bookingDate, LocalDate valueDate, String narration, String reference,
                           long amountMinor, long balanceAfterMinor, String category, List<String> settlesStatementKeys,
                           String plantedRole) {
        public BankLine {
            settlesStatementKeys = List.copyOf(settlesStatementKeys);
        }
    }

    public record BankStatement(String moneyAccountCode, String ledgerAccountCode, String bankNameEn,
                                String bankNameAr, String accountNumber, String statementRef, String format,
                                String fileName, String role, LocalDate periodStart, LocalDate periodEnd,
                                LocalDate openingBalanceDate, long openingMinor, long closingMinor,
                                List<BankLine> lines) {
        public BankStatement {
            lines = List.copyOf(lines);
        }

        public long creditsMinor() {
            return lines.stream().mapToLong(BankLine::amountMinor).filter(a -> a > 0).sum();
        }

        public long debitsMinor() {
            return -lines.stream().mapToLong(BankLine::amountMinor).filter(a -> a < 0).sum();
        }
    }

    // ---------------------------------------------------------------- go-live

    public record TbLine(String accountCode, String accountName, long debitMinor, long creditMinor) {
    }

    public record PendingCodItem(String accountCode, String providerCode, String awb, String orderRef,
                                 LocalDate deliveredOn, long codMinor) {
        public String openItemKey() {
            return "SHIPMENT:" + awb;
        }
    }

    public record RemittanceInTransitItem(String accountCode, String providerCode, String statementRef,
                                          LocalDate periodStart, LocalDate periodEnd, LocalDate statementDate,
                                          long netMinor) {
        public String openItemKey() {
            return "REMIT:" + providerCode + ":" + statementRef;
        }
    }

    public record BankBalanceItem(String accountCode, String moneyAccountCode, String bankName,
                                  LocalDate balanceDate, long balanceMinor) {
    }

    public record GoLive(LocalDate cutOverDate, List<TbLine> trialBalance, List<PendingCodItem> pendingCod,
                         List<RemittanceInTransitItem> remittancesInTransit, List<BankBalanceItem> bankBalances) {
        public GoLive {
            trialBalance = List.copyOf(trialBalance);
            pendingCod = List.copyOf(pendingCod);
            remittancesInTransit = List.copyOf(remittancesInTransit);
            bankBalances = List.copyOf(bankBalances);
        }

        public TbLine tb(String accountCode) {
            return trialBalance.stream().filter(t -> t.accountCode().equals(accountCode)).findFirst()
                    .orElseThrow(() -> new NoSuchElementException(accountCode));
        }
    }

    // ---------------------------------------------------------------- claim response

    public record ClaimResponseLine(String ticket, String awb, String decision, String reasonCode, long claimedMinor,
                                    long acceptedMinor, LocalDate responseDate) {
    }

    // ---------------------------------------------------------------- labels

    /**
     * A planted case. category is EXCEPTION (a detector must raise exceptionType), NO_EXCEPTION (a legitimate variant
     * that must raise nothing), BANK, REVISION, CLAIM_RESPONSE or GO_LIVE. facts carry the exact expected values.
     */
    public record PlantedCase(String id, String category, String exceptionType, String providerCode, String awb,
                              String statementRef, String fileName, Map<String, Object> facts) {
    }

    // ---------------------------------------------------------------- lookups

    public PlantedCase planted(String id) {
        return planted.stream().filter(p -> p.id().equals(id)).findFirst()
                .orElseThrow(() -> new NoSuchElementException("no planted case " + id));
    }

    public Shipment shipment(String awb) {
        return shipments.stream().filter(s -> s.awb().equals(awb)).findFirst()
                .orElseThrow(() -> new NoSuchElementException("no shipment " + awb));
    }

    public ProviderStatement statement(String providerCode, String statementRef, int revision) {
        return statements.stream()
                .filter(s -> s.providerCode().equals(providerCode) && s.statementRef().equals(statementRef)
                        && s.revision() == revision)
                .findFirst().orElseThrow(() -> new NoSuchElementException(providerCode + ":" + statementRef));
    }

    public BankStatement bank(String moneyAccountCode) {
        return bankStatements.stream().filter(b -> b.moneyAccountCode().equals(moneyAccountCode)).findFirst()
                .orElseThrow(() -> new NoSuchElementException(moneyAccountCode));
    }
}
