package app.mizan.seed.generator;

import app.mizan.seed.generator.Drafts.ShipmentDraft;
import app.mizan.seed.generator.GeneratedWorld.BankLine;
import app.mizan.seed.generator.GeneratedWorld.BankStatement;
import app.mizan.seed.generator.GeneratedWorld.ClaimResponseLine;
import app.mizan.seed.generator.GeneratedWorld.CodChange;
import app.mizan.seed.generator.GeneratedWorld.Fee;
import app.mizan.seed.generator.GeneratedWorld.GoLive;
import app.mizan.seed.generator.GeneratedWorld.PendingCodItem;
import app.mizan.seed.generator.GeneratedWorld.PlantedCase;
import app.mizan.seed.generator.GeneratedWorld.ProviderStatement;
import app.mizan.seed.generator.GeneratedWorld.Shipment;
import app.mizan.seed.generator.GeneratedWorld.ShipmentLine;
import app.mizan.seed.generator.GeneratedWorld.StatementLine;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Ground truth for every planted case (labels.json, docs/spec/generator.md section 7). */
final class PlantedCases {

    static final LocalDate BUSINESS_DATE = GeneratorConfig.BUSINESS_DATE;
    static final int ADVANCE_BD = 10;

    private PlantedCases() {
    }

    static Map<String, Object> facts(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    static List<PlantedCase> build(WorldGenerator g, GeneratedWorld w, EgCalendar cal) {
        List<PlantedCase> out = new ArrayList<>();
        Contract swift = g.contracts().get("SWIFT");
        Contract nile = g.contracts().get("NILE");
        ProviderStatement rev1 = w.statement("SWIFT", "SWF-2026-10", 1);
        ProviderStatement rev2 = w.statement("SWIFT", "SWF-2026-10", 2);
        Set<String> pendingAwbs = w.goLive().pendingCod().stream().map(PendingCodItem::awb)
                .collect(Collectors.toSet());

        // ---- Swift delivered-not-remitted (three, October) and the claim response
        List<ShipmentDraft> dnr = new ArrayList<>(g.dnr);
        dnr.sort(Comparator.comparing(ShipmentDraft::finalOn).thenComparing(s -> s.awb));
        int threshold = swift.expectedLagBd() + swift.graceBd();
        for (int i = 0; i < dnr.size(); i++) {
            ShipmentDraft s = dnr.get(i);
            ClaimResponseLine resp = w.claimResponse().stream().filter(c -> c.awb().equals(s.awb)).findFirst()
                    .orElseThrow();
            int window = swift.claimWindowsBd().get("DELIVERED_NOT_REMITTED");
            out.add(new PlantedCase("SWIFT_DNR_" + (i + 1), "EXCEPTION", "DELIVERED_NOT_REMITTED", "SWIFT", s.awb,
                    null, "opening-items-swift-pending-cod.csv", facts(
                    "evidenceKey", "DELIVERED_NOT_REMITTED:SWIFT:" + s.awb,
                    "orderRef", "SB" + s.order.number,
                    "deliveredOn", s.finalOn(),
                    "codMinor", s.collectedMinor,
                    "exposureMinor", s.collectedMinor,
                    "inPendingCodExport", pendingAwbs.contains(s.awb),
                    "onOctoberStatementRev1", rev1.lines().stream().anyMatch(l -> l.awb().equals(s.awb)),
                    "onOctoberStatementRev2", rev2.lines().stream().anyMatch(l -> l.awb().equals(s.awb)),
                    "ageBdAtBusinessDate", cal.businessDaysBetween(s.finalOn(), BUSINESS_DATE),
                    "contractLagPlusGraceBd", threshold,
                    "liabilityRule", swift.liabilityFor("DELIVERED_NOT_REMITTED").get("rule").asString(),
                    "liabilityCapMinor", swift.liabilityFor("DELIVERED_NOT_REMITTED").path("capMinor").asLong(0),
                    "claimableMinor", swift.claimable("DELIVERED_NOT_REMITTED", s.collectedMinor),
                    "claimWindowBd", window,
                    "deadlineFromDeliveredOn", cal.addBusinessDays(s.finalOn(), window),
                    "claimTicket", resp.ticket(),
                    "claimDecision", resp.decision(),
                    "claimReasonCode", resp.reasonCode(),
                    "claimAcceptedMinor", resp.acceptedMinor())));
        }

        // ---- Swift October re-issue
        List<Map<String, Object>> feeCorrections = new ArrayList<>();
        for (ShipmentDraft s : g.rev1MissingCodFee.stream().sorted(Comparator.comparing(x -> x.awb)).toList()) {
            StatementLine l1 = line(rev1, s.awb);
            StatementLine l2 = line(rev2, s.awb);
            feeCorrections.add(facts("awb", s.awb, "feeType", "COD_COLLECTION", "rev1FeeMinor",
                    l1.fee("COD_COLLECTION"), "rev2FeeMinor", l2.fee("COD_COLLECTION"), "rev1NetMinor", l1.netMinor(),
                    "rev2NetMinor", l2.netMinor()));
        }
        StatementLine typo1 = line(rev1, g.rev1CodTypo.awb);
        StatementLine typo2 = line(rev2, g.rev1CodTypo.awb);
        StatementLine added = line(rev2, g.rev2Added.awb);
        out.add(new PlantedCase("SWIFT_OCT_REISSUE", "REVISION", null, "SWIFT", null, "SWF-2026-10",
                rev2.fileName(), facts(
                "businessKey", "SWIFT:SWF-2026-10",
                "rev1File", rev1.fileName(),
                "rev2File", rev2.fileName(),
                "rev1StatementDate", rev1.statementDate(),
                "rev2StatementDate", rev2.statementDate(),
                "rev1LineCount", rev1.lines().size(),
                "rev2LineCount", rev2.lines().size(),
                "rev1NetMinor", rev1.netMinor(),
                "rev2NetMinor", rev2.netMinor(),
                "netChangeMinor", rev2.netMinor() - rev1.netMinor(),
                "feeCorrections", feeCorrections,
                "amountChange", facts("awb", g.rev1CodTypo.awb, "rev1CodMinor", typo1.codMinor(), "rev2CodMinor",
                        typo2.codMinor(), "rev1CodFeeMinor", typo1.fee("COD_COLLECTION"), "rev2CodFeeMinor",
                        typo2.fee("COD_COLLECTION"), "rev1NetMinor", typo1.netMinor(), "rev2NetMinor",
                        typo2.netMinor()),
                "addedAwb", facts("awb", added.awb(), "deliveredOn", added.eventDate(), "codMinor", added.codMinor(),
                        "netMinor", added.netMinor(), "inPendingCodExport", pendingAwbs.contains(added.awb()),
                        "ageBdAtBusinessDate", cal.businessDaysBetween(added.eventDate(), BUSINESS_DATE)),
                "unknownShipments", 0,
                "remittedToPcbOn", LocalDate.of(2026, 11, 19),
                "remittedMinor", rev2.netMinor())));

        // ---- the expiring Nile FEE_OVERCHARGE on a pre-posted statement
        ProviderStatement expStmt = w.statements().stream().filter(s -> s.providerCode().equals("NILE")).toList()
                .get(g.expiringOverchargeStatement);
        out.add(overcharge("NILE_EXPIRING_FEE_OVERCHARGE", g, nile, expStmt, g.expiringOvercharge, "DELIVERY", cal,
                true));

        // ---- S8 (26-30 Nov, new layout)
        ProviderStatement s8 = w.statements().stream().filter(s -> s.statementRef().equals("NE-20261126"))
                .findFirst().orElseThrow();
        Shipment shortShip = w.shipment(g.s8Short.awb);
        CodChange after = shortShip.codChanges().get(0);
        StatementLine shortLine = line(s8, g.s8Short.awb);
        out.add(new PlantedCase("NILE_S8_SHORT_COLLECTION", "EXCEPTION", "SHORT_COLLECTION", "NILE",
                g.s8Short.awb, s8.statementRef(), s8.fileName(), facts(
                "evidenceKey", "SHORT_COLLECTION:NILE:" + g.s8Short.awb,
                "orderRef", "SB" + g.s8Short.order.number,
                "deliveredOn", g.s8Short.finalOn(),
                "expectedCodMinor", shortShip.expectedCodMinor(),
                "statementCodMinor", shortLine.codMinor(),
                "shortMinor", shortShip.expectedCodMinor() - shortLine.codMinor(),
                "exposureMinor", shortShip.expectedCodMinor() - shortLine.codMinor(),
                "codChangeAfterOutForDelivery", facts("sequence", after.sequence(), "oldCodMinor", after.oldMinor(),
                        "newCodMinor", after.newMinor(), "changedAt", WebhookBuilder.cairo(after.changedAt()),
                        "outForDeliveryAt", WebhookBuilder.cairo(shortShip.outForDeliveryAt()),
                        "explainsShort", false),
                "claimWindowBd", nile.claimWindowsBd().get("SHORT_COLLECTION"),
                "deadlineFromStatementDate", cal.addBusinessDays(s8.statementDate(),
                        nile.claimWindowsBd().get("SHORT_COLLECTION")))));
        out.add(overcharge("NILE_S8_FEE_OVERCHARGE_DELIVERY", g, nile, s8, g.s8DeliveryOvercharge, "DELIVERY", cal,
                false));
        out.add(overcharge("NILE_S8_FEE_OVERCHARGE_COD", g, nile, s8, g.s8CodFeeOvercharge, "COD_COLLECTION", cal,
                false));

        Shipment legit = w.shipment(g.s8LegitCodEdit.awb);
        CodChange before = legit.codChanges().get(0);
        out.add(new PlantedCase("NILE_S8_LEGIT_COD_EDIT", "NO_EXCEPTION", null, "NILE", legit.awb(),
                s8.statementRef(), s8.fileName(), facts(
                "orderRef", "SB" + g.s8LegitCodEdit.order.number,
                "orderTotalMinor", legit.initialCodMinor(),
                "codChangeBeforeOutForDelivery", facts("sequence", before.sequence(), "oldCodMinor",
                        before.oldMinor(), "newCodMinor", before.newMinor(), "changedAt",
                        WebhookBuilder.cairo(before.changedAt()), "outForDeliveryAt",
                        WebhookBuilder.cairo(legit.outForDeliveryAt())),
                "expectedCodMinor", legit.expectedCodMinor(),
                "statementCodMinor", line(s8, legit.awb()).codMinor(),
                "feesMatchContract", true)));

        Shipment partial = w.shipment(g.s8Partial.awb);
        List<Map<String, Object>> partialLines = new ArrayList<>();
        for (ShipmentLine l : partial.lines()) {
            partialLines.add(facts("sku", l.sku(), "quantity", l.qty(), "deliveredQuantity", l.deliveredQty(),
                    "grossMinor", l.grossMinor(), "deliveredGrossMinor", l.deliveredGrossMinor()));
        }
        long partialShipping = w.orders().stream().filter(o -> o.id() == partial.orderId()).findFirst().orElseThrow()
                .shippingMinor();
        out.add(new PlantedCase("NILE_S8_PARTIAL_DELIVERY", "NO_EXCEPTION", null, "NILE", partial.awb(),
                s8.statementRef(), s8.fileName(), facts(
                "orderRef", "SB" + g.s8Partial.order.number,
                "orderTotalMinor", partial.expectedCodMinor(),
                "lines", partialLines,
                "shippingMinor", partialShipping,
                "collectedMinor", partial.collectedCodMinor(),
                "rule", "collected = shipping + sum(HALF_UP(line gross x delivered qty / qty))",
                "statementCodMinor", line(s8, partial.awb()).codMinor(),
                "feesMatchContract", true)));

        Shipment refusal = w.shipment(g.s8RefusalFee.awb);
        out.add(new PlantedCase("NILE_S8_REFUSAL_FEE", "NO_EXCEPTION", null, "NILE", refusal.awb(),
                s8.statementRef(), s8.fileName(), facts(
                "orderRef", "SB" + g.s8RefusalFee.order.number,
                "returnReason", "REFUSED",
                "orderTotalMinor", refusal.expectedCodMinor(),
                "customerRefusalFeeMinor", refusal.refusalFeeMinor(),
                "statementCodMinor", line(s8, refusal.awb()).codMinor(),
                "feesMatchContract", true)));

        StatementLine first = s8.lines().get(0);
        out.add(new PlantedCase("NILE_S8_NEW_LAYOUT", "LAYOUT", null, "NILE", null, s8.statementRef(), s8.fileName(),
                facts(
                "layout", s8.layout(),
                "sheets", List.of(StatementWriters.NILE_V2_DATA_SHEET, StatementWriters.NILE_V2_SUMMARY_SHEET),
                "headerRows", 2,
                "mergedHeaderRanges", StatementWriters.NILE_V2_MERGED_RANGES,
                "firstDataRow", 3,
                "amountDigits", "ARABIC_INDIC text (U+0660-U+0669, U+066C thousands, U+066B decimal)",
                "negativeAmounts", "parentheses",
                "dates", "dd/MM/yyyy text",
                "lineCount", s8.lines().size(),
                "firstLineAwb", first.awb(),
                "firstLineCodText", Amounts.arabicIndic(first.codMinor()),
                "codMinor", s8.codMinor(),
                "feesMinor", s8.feesNetMinor(),
                "vatMinor", s8.vatMinor(),
                "netMinor", s8.netMinor())));

        // ---- legitimate variants on pre-posted statements
        variant(out, w, "NILE_EXCHANGE", g.nileExchange, cal);
        variant(out, w, "SHIPHUB_EXCHANGE", g.shipHubExchange, cal);
        variant(out, w, "NILE_RETURN_PICKUP", g.nileReturnPickup, cal);
        variant(out, w, "SHIPHUB_RETURN_PICKUP", g.shipHubReturnPickup, cal);
        variant(out, w, "NILE_CASH_COLLECTION", g.nileCashCollection, cal);

        // ---- banks
        long[] nileNets = g.nileNets();
        for (BankStatement b : w.bankStatements()) {
            for (BankLine l : b.lines()) {
                out.add(bankCase(b, l, nileNets, cal, w));
            }
        }

        // ---- claim response
        List<Map<String, Object>> respLines = new ArrayList<>();
        for (ClaimResponseLine c : w.claimResponse()) {
            respLines.add(facts("awb", c.awb(), "decision", c.decision(), "reasonCode", c.reasonCode(),
                    "claimedMinor", c.claimedMinor(), "acceptedMinor", c.acceptedMinor()));
        }
        out.add(new PlantedCase("SWIFT_CLAIM_RESPONSE", "CLAIM_RESPONSE", "DELIVERED_NOT_REMITTED", "SWIFT", null,
                null, "swift-claim-response.csv", facts(
                "ticket", w.claimResponse().get(0).ticket(),
                "responseDate", w.claimResponse().get(0).responseDate(),
                "accepted", w.claimResponse().stream().filter(c -> c.decision().equals("ACCEPTED")).count(),
                "rejected", w.claimResponse().stream().filter(c -> c.decision().equals("REJECTED")).count(),
                "acceptedMinor", w.claimResponse().stream().mapToLong(ClaimResponseLine::acceptedMinor).sum(),
                "lines", respLines)));

        // ---- go-live tie-out
        GoLive gl = w.goLive();
        long pendingSum = gl.pendingCod().stream().mapToLong(PendingCodItem::codMinor).sum();
        out.add(new PlantedCase("GO_LIVE_TIE_OUT", "GO_LIVE", null, null, null, null, "opening-tb.csv", facts(
                "cutOverDate", gl.cutOverDate(),
                "openingPeriod", "OPENING 2026-10-01..2026-10-31",
                "pendingCodCount", gl.pendingCod().size(),
                "pendingCodMinor", pendingSum,
                "tb1200Minor", gl.tb("1200").debitMinor(),
                "remittanceInTransitMinor", gl.remittancesInTransit().get(0).netMinor(),
                "tb1210Minor", gl.tb("1210").debitMinor(),
                "pcbBalanceMinor", gl.bankBalances().get(0).balanceMinor(),
                "dtbBalanceMinor", gl.bankBalances().get(1).balanceMinor(),
                "tb3900CreditMinor", gl.tb("3900").creditMinor(),
                "dnrAwbsInPendingCod", dnr.stream().map(s -> s.awb).toList())));
        return out;
    }

    private static StatementLine line(ProviderStatement s, String awb) {
        return s.lines().stream().filter(l -> l.awb().equals(awb)).findFirst()
                .orElseThrow(() -> new IllegalStateException(awb + " not on " + s.statementRef()));
    }

    private static PlantedCase overcharge(String id, WorldGenerator g, Contract c, ProviderStatement st,
                                          ShipmentDraft s, String feeType, EgCalendar cal, boolean expiring) {
        StatementLine l = line(st, s.awb);
        long charged = l.fee(feeType);
        long expected = g.fees().expectedNet(s).getOrDefault(feeType, 0L);
        long over = charged - expected;
        long overVat = c.vat(charged) - c.vat(expected);
        int window = c.claimWindowsBd().get("FEE_OVERCHARGE");
        LocalDate fromStatement = cal.addBusinessDays(st.statementDate(), window);
        LocalDate fromEvent = cal.addBusinessDays(l.eventDate(), window);
        Map<String, Object> f = facts(
                "evidenceKey", "FEE_OVERCHARGE:" + st.providerCode() + ":" + st.statementRef() + ":" + s.awb + ":"
                        + feeType,
                "orderRef", "SB" + s.order.number,
                "feeType", feeType,
                "zone", s.zone,
                "weightGrams", s.weightGrams,
                "statementCodMinor", l.codMinor(),
                "chargedMinor", charged,
                "expectedMinor", expected,
                "overchargeMinor", over,
                "overchargeVatMinor", overVat,
                "exposureMinor", over + overVat,
                "rule", feeType.equals("DELIVERY")
                        ? "rate card " + s.zone + " band <= " + c.weightBand(s.zone, s.weightGrams) + " g"
                        : "COD fee " + c.codRateBp() + " bp of collected, clamped [" + c.codMinMinor() + ", "
                        + c.codMaxMinor() + "]",
                "eventDate", l.eventDate(),
                "statementDate", st.statementDate(),
                "claimWindowBd", window,
                "deadlineFromStatementDate", fromStatement,
                "deadlineFromEventDate", fromEvent,
                "bdFromBusinessDateToDeadlineFromStatementDate", cal.businessDaysBetween(BUSINESS_DATE, fromStatement),
                "bdFromBusinessDateToDeadlineFromEventDate", cal.businessDaysBetween(BUSINESS_DATE, fromEvent));
        if (expiring) {
            LocalDate advanced = cal.addBusinessDays(BUSINESS_DATE, ADVANCE_BD);
            f.put("prePostedStatement", true);
            f.put("businessDateAfterAdvance", advanced);
            f.put("expiredAfterAdvance", fromStatement.isBefore(advanced) && fromEvent.isBefore(advanced));
        }
        return new PlantedCase(id, "EXCEPTION", "FEE_OVERCHARGE", st.providerCode(), s.awb, st.statementRef(),
                st.fileName(), f);
    }

    private static void variant(List<PlantedCase> out, GeneratedWorld w, String id, ShipmentDraft s,
                                EgCalendar cal) {
        ProviderStatement st = w.statements().stream()
                .filter(x -> x.providerCode().equals(s.providerCode)
                        && x.lines().stream().anyMatch(l -> l.awb().equals(s.awb)))
                .findFirst().orElseThrow();
        StatementLine l = line(st, s.awb);
        Shipment sh = w.shipment(s.awb);
        List<Map<String, Object>> fees = new ArrayList<>();
        for (Fee f : l.fees()) {
            fees.add(facts("type", f.type(), "netMinor", f.netMinor(), "vatMinor", f.vatMinor()));
        }
        out.add(new PlantedCase(id, "NO_EXCEPTION", null, s.providerCode, s.awb, st.statementRef(), st.fileName(),
                facts(
                "kind", s.kind,
                "carrier", s.carrierCode,
                "orderRef", "SB" + s.order.number,
                "relatedAwb", sh.relatedAwb(),
                "eventDate", l.eventDate(),
                "statementCodMinor", l.codMinor(),
                "fees", fees,
                "netMinor", l.netMinor(),
                "newLines", sh.lines().stream().map(x -> x.sku() + " x" + x.qty()).toList(),
                "returnedLines", sh.returnedLines().stream().map(x -> x.sku() + " x" + x.qty()).toList(),
                "feesMatchContract", true)));
    }

    private static PlantedCase bankCase(BankStatement b, BankLine l, long[] nileNets, EgCalendar cal,
                                        GeneratedWorld w) {
        String expected = switch (l.plantedRole()) {
            case "PCB_SWIFT_SEP_EXACT_REF", "PCB_SWIFT_OCT_EXACT_REF", "DTB_SHIPHUB_EXACT_REF" ->
                    "AUTO_MATCH_EXACT_REFERENCE";
            case "PCB_NILE_UNIQUE_SUBSET" -> "AUTO_MATCH_SUBSET_SUM_UNIQUE";
            case "PCB_NILE_AMBIGUOUS" -> "REVIEW_AMBIGUOUS_TWO_SOLUTIONS";
            case "PCB_NILE_AMOUNT_AND_DATE" -> "AUTO_MATCH_AMOUNT_AND_DATE";
            case "PCB_NILE_LEFTOVER" -> "UNMATCHED_LEFTOVER_MANUAL_MATCH";
            case "PCB_RENT_SYSTEM_OF_RECORD" -> "RULE_SYSTEM_OF_RECORD";
            case "PCB_OWN_TRANSFER_TO_DTB", "DTB_OWN_TRANSFER_FROM_PCB" -> "RULE_OWN_TRANSFER";
            default -> "RULE_BANK_CHARGES";
        };
        Map<String, Object> f = facts(
                "moneyAccount", b.moneyAccountCode(),
                "lineNo", l.lineNo(),
                "bookingDate", l.bookingDate(),
                "valueDate", l.valueDate(),
                "amountMinor", l.amountMinor(),
                "narration", l.narration(),
                "reference", l.reference(),
                "category", l.category(),
                "expectedOutcome", expected,
                "settlesStatementKeys", l.settlesStatementKeys());
        if (l.category().equals("REMITTANCE") && b.moneyAccountCode().equals("PCB-EGP")
                && l.reference() == null) {
            f.put("nileSubsetSolutionsExact", WorldGenerator.countSubsets(nileNets, l.amountMinor(), 0));
            f.put("nileSubsetSolutionsWithinTolerance",
                    WorldGenerator.countSubsets(nileNets, l.amountMinor(), WorldGenerator.BANK_TOLERANCE_MINOR));
            List<LocalDate> stmtDates = w.statements().stream()
                    .filter(s -> l.settlesStatementKeys().contains(s.statementKey()))
                    .map(ProviderStatement::statementDate).toList();
            f.put("bdAfterLatestStatementDate", cal.businessDaysBetween(
                    stmtDates.stream().max(LocalDate::compareTo).orElseThrow(), l.valueDate()));
        }
        return new PlantedCase(l.plantedRole() + "_" + b.moneyAccountCode().substring(0, 3) + "_" + l.lineNo(),
                "BANK", null, null, null, b.statementRef(), b.fileName(), f);
    }
}
