# Generator: the Sahra Botanicals world (`app.mizan.seed.generator`)

Pure Java (JDK, Jackson 3, Apache POI 6.0.1, commons-csv 1.14.1). No Spring, no database, nothing else from
`app.mizan`. Everything is fictional: companies, banks, people (names from a fixed list, phones `+201000xxxxxx`, emails
`@example.com`). Same `GeneratorConfig` gives the same world and **byte-identical files** (tested by hashing).

## 1. Entry points

| API | Use |
|---|---|
| `GeneratorConfig.defaults()` | R1 demo world: seed `20261101`, 880 background November orders (925 with planted ones), history Aug-Oct 160/170/175 Swift orders, November shares SWIFT 35 / NILE 40 / SHIPHUB 25 |
| `GeneratorConfig.heldOutDefaults()` | Frozen R3 eval world: effective seed `Long.reverse(seed) ^ 0x6D697A616E48`, every planted case on other AWBs/days (section 7.4) |
| `WorldGenerator.generate(cfg)` | `GeneratedWorld` (records: products, customers, orders, shipments, webhooks, statements, bank statements, go-live, claim response, planted cases) |
| `WorldFiles.render(world)` | `Map<String, byte[]>` of every file below, stable order, `manifest.json` last |
| `GeneratorMain [outDir] [--held-out] [--seed=N]` | Writes the files (default `target/generated`) and prints sizes and SHA-256 prefixes |
| `Contract.loadAll()`, `Catalog.load()`, `EgCalendar.INSTANCE` | Classpath seed data and the SPEC 6.5 calendar, reusable by the seed builder |

Classpath resources (`src/main/resources/seed/`): `contracts/SWIFT.json`, `NILE.json`, `LOTUS.json`, `CANAL.json`,
`SHIPHUB.json` (each the SPEC 5.5a `terms` object of contract version 1), `contracts/providers.json` (provider index:
code, kind, names EN/AR, contract file, effective dates, cadence, layout, remits-to account, AWB prefix, aggregator),
`catalog/products.json` (40 SKUs: sku, category, nameEn, nameAr, VAT-inclusive `priceMinor`, `unitCostMinor`, `grams`;
`packagingGrams` 150, `vatRateBp` 1400).

## 2. Files

| File | Role | Kind (intake) | Content |
|---|---|---|---|
| `history/swift-statement-2026-08.csv`, `-09.csv` | HISTORY | REMITTANCE | Swift Aug/Sep statements (benchmarks only; Sep is the go-live remittance in transit) |
| `swift-statement-2026-10.csv` | TOUR_SAMPLE | REMITTANCE | Swift October, first issue (tour step 5) |
| `swift-statement-2026-10-rev2.csv` | TOUR_SAMPLE | REMITTANCE | Corrected re-issue, same business key `SWIFT:SWF-2026-10` (step 7) |
| `nile-statement-2026-11-01.xlsx` ... `-11-22.xlsx` (7) | SEED_UPLOAD | REMITTANCE | Nile 1-25 Nov, old layout |
| `nile-statement-2026-11-26.xlsx` | TOUR_SAMPLE | REMITTANCE | Nile 26-30 Nov, new hard layout (step 6) |
| `shiphub-statement-2026-11-01/08/15/22.xlsx` | SEED_UPLOAD | REMITTANCE | ShipHub weekly (Sun-Sat) |
| `pcb-statement-2026-11.xlsx` | TOUR_SAMPLE | BANK | PCB November (step 8) |
| `dtb-statement-2026-11.mt940` | SEED_UPLOAD | BANK | DTB November MT940 |
| `swift-claim-response.csv` | TOUR_SAMPLE | COURIER_RESPONSE | Swift's answer to the DNR claim (step 11) |
| `opening-tb.csv` | SEED_UPLOAD | OPENING_TB | Control accounts at cut-over |
| `opening-items-swift-pending-cod.csv`, `opening-items-swift-remittance-in-transit.csv`, `opening-items-bank-balances.csv` | SEED_UPLOAD | OPENING_ITEMS | Open items at cut-over |
| `webhooks.jsonl` | DATA | - | November webhook stream in replay order (section 5) |
| `backfill-orders.jsonl` | DATA | - | Reference-only Swift orders whose parcel reached its final status in October (176) |
| `labels.json` | DATA | - | Ground truth (section 8) |
| `manifest.json` | DATA | - | `{generator, seed, heldOut, businessDate, files:[{name, role, kind, providerCode?, statementRef?, revision?, layout?, moneyAccountCode?, bytes, sha256}]}` for every other file |

Common conventions: amounts are EGP; CSV files are UTF-8 without BOM, RFC 4180, CRLF, plain decimals with a dot and
two decimals (`1234.50`, `-91.20`); JSON is UTF-8 with LF; XLSX files have fixed core properties (creator = the
fictional provider/bank, `created` = `modified` = 09:00 Cairo on the statement date, revision `1`), and every zip
entry is stamped `2026-12-01 00:00` (DOS time) by `DeterministicZip`.

## 3. Layouts

### 3.1 Swift Courier CSV (`SWIFT_CSV`)
Row 1 header (15 columns): `Statement No,Statement Date,AWB,Order No,Event Date,Status,Return Reason,Weight (kg),COD Amount,Delivery Fee,COD Fee,Return Fee,Refusal Fee,VAT,Net Payable`.
Data rows ordered by event date then AWB: statement ref (`SWF-2026-10`), statement date and event date ISO
`yyyy-MM-dd`, AWB `SW` + 8 digits, order `SB7326`, Status `DELIVERED` | `PARTIALLY DELIVERED` | `RETURNED`, Return
Reason `REFUSED` | `UNREACHABLE` | empty, weight `0.65`, amounts plain decimals (VAT = sum of per-fee VAT; Net Payable
= COD - fees - VAT, may be negative). Last row footer: `TOTAL` in A, empty B, line count in C, empty D-H, column sums
in I-O. Example footer: `TOTAL,,172,,,,,,87766.90,8880.00,991.36,200.00,425.00,1469.57,75800.97`.

### 3.2 Nile Express XLSX, old layout (`NILE_XLSX_V1`, 1-25 Nov)
One sheet `كشف حساب`, right-to-left, row 1 frozen. Row 1 headers A-K:
`رقم البوليصة` (AWB) | `رقم الطلب` (order `SB7577`) | `تاريخ التسليم` (date cell, format `dd/mm/yyyy`) | `الحالة` |
`مبلغ التحصيل` (COD) | `رسوم الشحن` (DELIVERY) | `رسوم التحصيل` (COD_COLLECTION) | `رسوم المرتجع` (RETURN) |
`رسوم رفض الاستلام` (REFUSAL) | `ضريبة القيمة المضافة` (VAT) | `الصافي` (net). Amounts are numeric cells `#,##0.00`.
Data from row 2; then one empty row; then the summary block, labels in A and values in B, 8 rows:
`رقم الكشف` (ref text `NE-20261101`), `من تاريخ` (date cell), `إلى تاريخ` (date cell), `عدد الشحنات` (number),
`إجمالي التحصيل`, `إجمالي الرسوم` (fees net of VAT), `إجمالي الضريبة`, `صافي المستحق` (numbers).

### 3.3 Nile Express XLSX, new layout (`NILE_XLSX_V2`, `nile-statement-2026-11-26.xlsx`)
Sheet 1 `تفاصيل الشحنات` (RTL, rows 1-2 frozen), two header rows with merged cells
`A1:A2`, `B1:E1`, `F1:F2`, `G1:J1`, `K1:L1`:

| | A | B | C | D | E | F | G | H | I | J | K | L |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Row 1 | `م` | `بيانات الشحنة` | | | | `مبلغ التحصيل` | `الرسوم` | | | | `الإجمالي` | |
| Row 2 | | `رقم البوليصة` | `رقم الطلب` | `تاريخ التسليم` | `الحالة` | | `الشحن` | `التحصيل` | `المرتجع` | `رفض الاستلام` | `الضريبة` | `الصافي` |

Data from row 3; every cell is a **text** cell: A serial in Arabic-Indic digits (`١`), B AWB (Latin), C order number
in Arabic-Indic digits **without** the `SB` prefix (`٨١٩٦` = SB8196), D date text `dd/MM/yyyy` (Latin digits),
E status, F-L amounts as Arabic-Indic text: digits U+0660-U+0669, thousands U+066C `٬`, decimal U+066B `٫`, negatives
in parentheses (`(٢٢٫٩٦)` = -22.96). No footer on this sheet. Sheet 2 `ملخص` (RTL): A1-A8 labels `رقم الكشف`,
`الفترة من`, `الفترة إلى`, `عدد الشحنات`, `إجمالي التحصيل`, `إجمالي الرسوم`, `إجمالي الضريبة`, `صافي المستحق`;
B1 ref `NE-20261126`, B2/B3 date text, B4 count (Arabic-Indic), B5-B8 amounts (Arabic-Indic text).
`Amounts.parseArabicIndic` parses the amount form back.

Nile status texts (both layouts): `تم التسليم` DELIVERED, `تسليم جزئي` PARTIALLY_DELIVERED, `رفض الاستلام`
RETURNED/REFUSED, `مرتجع - تعذر التسليم` RETURNED/UNREACHABLE, `استبدال` EXCHANGE, `استرجاع` RETURN_PICKUP,
`تحصيل نقدي` CASH_COLLECTION.

### 3.4 ShipHub XLSX (`SHIPHUB_XLSX`)
Sheet `Statement` (LTR). A1 `ShipHub Egypt - Merchant Settlement Statement (fictional)`; A2:B2 `Statement No` /
`SH-20261101`; A3:B3 `Merchant` / `Sahra Botanicals Egypt (fictional)`; A4:B4 `Period From`, A5:B5 `Period To`,
A6:B6 `Statement Date` (date cells `yyyy-mm-dd`); row 7 empty; row 8 header A-O:
`AWB, Carrier, Merchant Order, Event Date, Status, Zone, Weight (kg), COD Collected, Delivery Fee, COD Fee, Return Fee, Refusal Fee, Aggregator Fee, VAT, Net`.
Data from row 9: Carrier `LOTUS` | `CANAL` (fees per the carrier's contract), order `SB7554`, date cell, Status
`Delivered`, `Partially Delivered`, `Refused`, `Returned - Unreachable`, `Exchange`, `Return Pickup`, `Cash Collection`,
Zone code (`CAIRO`...), weight number `0.00`, amounts numeric `#,##0.00`. Footer row right after the data: A `TOTAL`,
B line count, H-O sums. `Aggregator Fee` is fee type `OTHER` (500 per parcel + VAT).

### 3.5 PCB bank XLSX (`PCB_XLSX`)
Sheet `كشف الحساب` (RTL). A1 `بنك الهرم التجاري (بنك وهمي)`; A2 `كشف حساب جاري - جنيه مصري`; A3/B3 `اسم العميل` /
`صحرا بوتانيكالز مصر (شركة وهمية)`; A4/B4 `رقم الحساب` / `1002-3344-5566-01`; A5/B5 `الفترة` /
`من 01/11/2026 إلى 30/11/2026`, C5/D5 `العملة` / `EGP`; row 6 empty; row 7 header
`التاريخ | تاريخ القيمة | البيان | مدين | دائن | الرصيد`; row 8 opening row (A 01/11/2026, C `رصيد افتتاحي`, F the
cut-over balance); one row per transaction (A booking date, B value date: date cells `dd/mm/yyyy`; C narration; D debit
or E credit as positive numbers; F running balance); then C `إجمالي الحركات` with D/E totals; then C `رصيد ختامي`
with F closing balance.

### 3.6 DTB MT940 (`MT940`)
ASCII, CRLF, tags only (no SWIFT envelope), ends with a line `-`:
```
:20:DTB202611
:25:DTBEEGCA/1002003004
:28C:11/1
:60F:C261031EGP134402,35
:61:2611101110C6438,83NTRFSH-20261101//DTB2611100001
:86:SHIPHUB EGYPT SETTLEMENT SH-20261101
...
:61:2611301130D50,00NCHGNONREF//DTB2611300005
:86:ACCOUNT MAINTENANCE FEE NOV 2026
:62F:C261130EGP325965,86
-
```
`:61:` = value date YYMMDD, entry date MMDD, C/D, amount with comma, `NTRF`/`NCHG`, customer reference (statement ref,
`XFER-20261112` or `NONREF`), `//` bank reference.

### 3.7 Swift claim response CSV
Header `Swift Ticket,AWB,Decision,Reason Code,Claimed Amount,Accepted Amount,Response Date`; one row per claimed AWB
(ticket `SWC-2026-1187`, decision `ACCEPTED`/`REJECTED`, reason `REMITTANCE-MISSED`/`RTS-CONFIRMED`, date
2026-12-02); footer `TOTAL,<count>,,,<claimed sum>,<accepted sum>,`.

### 3.8 Go-live CSVs (cut-over 2026-11-01, opening period 2026-10-01..31)
- `opening-tb.csv`: `account_code,account_name,debit,credit`; rows 1110, 1120, 1200, 1210, 2100 (0.00/0.00), 3900
  (credit = total debits). Debits = credits.
- `opening-items-swift-pending-cod.csv`: `account_code,provider_code,awb,order_number,delivered_on,cod_amount,currency`
  (1200, one row per Swift parcel delivered in October with COD > 0, incl. the three DNR; sum = 1200). Suggested open
  item key `SHIPMENT:<awb>`.
- `opening-items-swift-remittance-in-transit.csv`: `account_code,provider_code,statement_ref,period_start,period_end,statement_date,net_amount,currency`
  (1210, `SWF-2026-09`, paid into PCB on 2 Nov). Suggested key `REMIT:SWIFT:SWF-2026-09`.
- `opening-items-bank-balances.csv`: `account_code,money_account_code,bank_name,balance_date,balance,currency`
  (1110 `PCB-EGP`, 1120 `DTB-EGP`, balance date 2026-10-31).

## 4. Contracts and fees

| Contract | CAIRO / ALEX / DELTA / CANAL / UPPER, bands <=1/2/3 kg (EGP) | +kg | COD fee | Return | Refusal merchant / customer | Payout, lag+grace | Liability caps |
|---|---|---|---|---|---|---|---|
| SWIFT (eff. 2024-01-01) | 45/55/65, 55/65/75, 55/65/75, 60/70/80, 70/80/90 | 10.00 | 1% min 5 max 50 | 25.00 | 25.00 / 0 | MONTHLY, 25+3 BD | DNR 2,000.00; LOST 3,000.00 |
| NILE (eff. 2026-11-01) | 40/50/60, 50/60/70, 45/55/65, 55/65/75, 65/75/85 | 8.00 | 0.75% min 4 max 40 | 20.00 | 20.00 / 50.00 | TWICE_WEEKLY, 4+2 | LOST 3,000.00 |
| LOTUS (via ShipHub) | 38/47/56, 48/57/66, 43/52/61, 50/59/68, 60/69/78 | 9.00 | 0.8% min 4 max 40 | 20.00 | 20.00 / 0 | VIA_AGGREGATOR, 5+2 | LOST 2,500.00 |
| CANAL (via ShipHub) | 42/51/60, 52/61/70, 47/56/65, 39/48/57, 62/71/80 | 9.00 | 1% min 5 max 45 | 22.00 | 22.00 / 0 | VIA_AGGREGATOR, 5+2 | LOST 2,500.00 |
| SHIPHUB (aggregator) | no rate card; `aggregatorFeeMinor` 500, `carriers` [LOTUS, CANAL] | - | - | - | - | WEEKLY, 5+2 | LOST 2,500.00 |

All: VAT 1400 bp per fee, HALF_UP per line, tolerance 1.00, claim windows (BD) DNR 60, SHORT_COLLECTION 20,
FEE_OVERCHARGE 20, DUPLICATE_CHARGE 30, STATUS_CONFLICT 20, WEIGHT_BAND_DISPUTE 20, SHORT_REMITTANCE 20, LOST_PARCEL
30, STATEMENT_DOES_NOT_FOOT 20; default liability FULL_EXPOSURE; response time Swift 10, others 7 BD. Zone map: CAIRO
Cairo, Giza; ALEX Alexandria; DELTA Dakahlia, Gharbia, Sharqia, Qalyubia, Monufia, Beheira; CANAL Port Said, Ismailia,
Suez; UPPER Minya, Asyut, Sohag, Qena, Luxor, Aswan (governorate = Shopify `province`).

Fee rules (`FeeEngine`; weight = declared grams = sum(unit grams x qty) + 150 g packaging; delivery = first band >=
weight, above 3 kg the 3 kg amount + `extraKgMinor` per started kg; COD fee on the statement COD, 0 when <= 0):

| Kind / status | Statement COD | Fees |
|---|---|---|
| FORWARD DELIVERED | collected (= last COD before out-for-delivery) | DELIVERY, COD_COLLECTION |
| FORWARD PARTIALLY_DELIVERED | shipping + sum(HALF_UP(line gross x delivered qty / qty)) | DELIVERY, COD_COLLECTION, RETURN |
| FORWARD RETURNED / REFUSED | customer refusal fee collected (Nile 50.00 on ~40% of refusals, else 0) | DELIVERY, REFUSAL (merchant), COD_COLLECTION on the refusal fee |
| FORWARD RETURNED / UNREACHABLE | 0 | DELIVERY, RETURN |
| EXCHANGE | new item gross - returned item gross (>= 0) | DELIVERY, COD_COLLECTION, RETURN |
| RETURN_PICKUP | minus the refund the courier pays out | RETURN |
| CASH_COLLECTION | the deposit collected | DELIVERY, COD_COLLECTION |
| any ShipHub line | as above per carrier contract | + OTHER (aggregator fee 5.00) |

Each fee's VAT = HALF_UP(fee x 14%); line net = COD - fees - VAT. Only the planted lines (section 7) deviate.

## 5. Webhooks (`webhooks.jsonl`, November only)

One JSON object per line: `{"seq":1,"connector":"SHOPIFY_MOCK"|"COURIER_FEED_MOCK","providerEventId":"<uuid>","topic":"...","occurredAt":"2026-11-01T07:12:00Z","body":{...}}`.
Order: `occurredAt`, then topic rank (orders/create, orders/updated, orders/cancelled, fulfillments/create,
shipments/cod_changed, shipments/status), order number, AWB, sequence. `providerEventId` = name-based UUID of
`seed|connector|topic|key` (stable per world). Default world: 4,275 events (925 orders/create, 7 orders/updated,
28 orders/cancelled, 823 fulfillments/create, 2,472 shipments/status, 20 shipments/cod_changed).

### 5.1 Shopify-shaped bodies (`SHOPIFY_MOCK`)
`orders/create`, `orders/updated` (store edit before fulfillment; body = order after the edit), `orders/cancelled`
(`financial_status` `voided`, `cancel_reason` `customer`). Money fields are decimal strings; times carry the Cairo
offset (`+02:00` in November, `+03:00` before 30 Oct in the backfill). Fields: `id` (13 digits),
`admin_graphql_api_id`, `name` (`#SB7510`), `order_number`, `email`, `phone`, `created_at`, `updated_at`,
`processed_at`, `cancelled_at`, `cancel_reason`, `currency` `EGP`, `presentment_currency`, `financial_status`
`pending`, `fulfillment_status` null, `taxes_included` true, `payment_gateway_names` `["Cash on Delivery (COD)"]`,
`total_line_items_price`, `total_discounts`, `subtotal_price`, `total_shipping_price`, `total_tax`, `total_price`,
`total_outstanding`, `discount_codes` `[{code, amount, type}]` (`WHITEFRIDAY20` 20% 19-29 Nov, `SAHRA10` 10%,
`CARE-GOODWILL` fixed_amount), `tags`, `note`, `customer {id, first_name, last_name, email, phone}`,
`shipping_address {first_name, last_name, address1, city, province, country "Egypt", country_code "EG", phone}`,
`line_items [{id, sku, title, quantity, price, total_discount, grams, taxable, requires_shipping, discount_allocations [{amount, discount_application_index}], tax_lines [{title "VAT", rate 0.14, price}]}]`,
`shipping_lines [{code "STANDARD", title, price, tax_lines}]`. Shipping 50.00 (VAT 6.14), free when the discounted
subtotal >= 1,000.00. Line VAT = HALF_UP(gross x 1400 / 11400); percentage discounts HALF_UP per line, fixed amounts
split by largest remainder.

`fulfillments/create`: `{id, order_id, name "#SB7510.1" (".2" for an exchange/return pickup), status "success",
created_at (30 min before pickup), service "manual", tracking_company ("Swift Courier" | "Nile Express" | "ShipHub"),
tracking_number (AWB), tracking_numbers, shipment_status null, line_items [{id, sku, quantity}]}`. None for
CASH_COLLECTION.

### 5.2 Courier feed bodies (`COURIER_FEED_MOCK`, money in minor units)
`shipments/status`: `{awb, provider (SWIFT|NILE|SHIPHUB), carrier (SWIFT|NILE|LOTUS|CANAL), kind, sequence, status
(IN_TRANSIT | OUT_FOR_DELIVERY | DELIVERED | PARTIALLY_DELIVERED | RETURNED), occurredAt (+02:00), order {id, name},
destination {governorate, city, zone}, declaredWeightGrams, currency, codAmountMinor (COD shown at that moment),
collectedCodMinor, refusalFeeCollectedMinor, returnReason (final event only; else null), lines [{sku, quantity,
deliveredQuantity (final only)}], returnedLines [{sku, quantity}], relatedAwb}`. A RETURN_PICKUP ends `DELIVERED`
(service done) with a negative `collectedCodMinor`.

`shipments/cod_changed`: `{awb, provider, carrier, kind, sequence, occurredAt, source "COURIER_DASHBOARD",
oldCodMinor, newCodMinor, currency, reason}`. `sequence` shares the shipment's sequence with the status events, so
"before out-for-delivery" = sequence lower than the OUT_FOR_DELIVERY event's. Courier-dashboard edits do not change the
Shopify order (commerce allocates the concession over lines, suggested by largest remainder).

### 5.3 `backfill-orders.jsonl`
One line per reference-only order to backfill: `{"order": <Shopify order body>, "shipment": <final shipments/status
body + "timeline": [{sequence, status, occurredAt}]>}`.

## 6. World and timeline
- Orders `#SB7001`-`#SB7509` are reference-only (Aug 1 - Oct 25, Swift only, every parcel final by Thu 29 Oct; ~3%
  cancelled); November orders `#SB7510`-`#SB8434` (numbered by order time). 1,400 customers over 18 governorates.
  November: ~84% delivered (~3% of them with a courier-dashboard COD cut of 5-15% before out-for-delivery), ~11%
  returned (65% refused, 35% unreachable), ~5% partial; ~2% store edits; ~3% cancelled; orders that cannot be
  delivered by 30 Nov stay unfulfilled (no parcel is in transit at the business date).
- Pickup same day before 12:00 on a business day, else next business day; transit CAIRO 1, ALEX/DELTA 1-2, CANAL 2,
  UPPER 2-3 BD; out-for-delivery 08:30-10:30, final event 11:00-20:00.
- AWBs assigned in pickup order: `SW`+8, `NE`+10, `LT`+9, `CP`+9 digits.
- Statements: Swift monthly `SWF-YYYY-MM` (Aug dated 10 Sep; Sep dated 22 Oct, paid 2 Nov; Oct dated Mon 9 Nov, rev2
  Mon 16 Nov, paid 19 Nov). Nile `NE-<period start>` for 1-3, 4-5, 8-10, 11-12, 15-17, 18-19, 22-25 (Sun-Wed, month-end
  deviation) and 26-30 Nov, dated the next business day. ShipHub `SH-<week start>` Sun-Sat, dated the Sunday after;
  paid to DTB on the following Tuesday (W4 is paid 1 Dec, outside the November MT940).

## 7. Planted cases (default world; all amounts EGP)

### 7.1 Swift
| Case | AWB / order | Facts |
|---|---|---|
| DELIVERED_NOT_REMITTED 1 | SW40319948 / SB7331 | delivered 2026-10-04, COD 906.00, 42 BD old at 2 Dec (threshold 25+3 = 28), claimable 906.00, claim ACCEPTED |
| DELIVERED_NOT_REMITTED 2 | SW40319970 / SB7355 | delivered 2026-10-05, COD 777.00, 41 BD, ACCEPTED |
| DELIVERED_NOT_REMITTED 3 | SW40320058 / SB7363 | delivered 2026-10-07, COD 2,632.00, 40 BD, claimable capped 2,000.00, REJECTED `RTS-CONFIRMED` |
| Oct re-issue: fee corrections | SW40320210, SW40320276 | COD fee 0.00 in rev1, 5.00 in rev2 (net 147.70 -> 142.00, 217.70 -> 212.00) |
| Oct re-issue: amount change | SW40319960 | COD 858.00 in rev1 (digit transposition), 588.00 in rev2; COD fee 8.58 -> 5.88 |
| Oct re-issue: AWB added | SW40320533 | delivered 2026-10-29, COD 728.00, net 668.40, in the pending-COD export, 24 BD old |

rev1: 172 lines, net 75,800.97 (dated 2026-11-09). rev2: 173 lines, net 76,191.05 (dated 2026-11-16) = the PCB
credit of 19 Nov. Every October line with COD > 0 clears a pending-COD item; RTO lines (COD 0) exist in the backfill
(zero UNKNOWN_SHIPMENT). Every other open Swift parcel is <= 24 BD old at 2 Dec. After "advance 10 BD" (16 Dec) Swift
deliveries of 2-5 Nov pass 28 BD under the contract lag (expected; P90 history may differ).

### 7.2 Nile and ShipHub exceptions
| Case | Statement | AWB / order | Facts |
|---|---|---|---|
| FEE_OVERCHARGE, expiring | NE-20261104 (pre-posted) | NE7204107783 / SB7577 | CAIRO, 250 g, DELIVERY 55.00 vs 40.00: overcharge 15.00 + VAT 2.10 = 17.10; delivered 2026-11-05, statement 2026-11-08; deadline (20 BD) 2026-12-06 from the statement date / 2026-12-03 from the event date = 2 / 1 BD after 2 Dec; expired at 16 Dec |
| SHORT_COLLECTION | NE-20261126 | NE7204109141 / SB8196 | expected 1,097.00, statement 897.00, short 200.00; a COD change 1,097.00 -> 897.00 at 10:34 *after* out-for-delivery (10:14) must not explain it |
| FEE_OVERCHARGE | NE-20261126 | NE7204109327 / SB8389 | CAIRO 580 g, DELIVERY 65.00 vs 40.00: 25.00 + 3.50 |
| FEE_OVERCHARGE | NE-20261126 | NE7204109167 / SB8195 | COD 1,116.00, COD fee 16.74 vs 8.37 (double rate): 8.37 + 1.17 |

Suggested evidence keys: `FEE_OVERCHARGE:<provider>:<statementRef>:<awb>:<feeType>`, `SHORT_COLLECTION:<provider>:<awb>`,
`DELIVERED_NOT_REMITTED:<provider>:<awb>`; exposure = net + VAT for fee overcharges.

### 7.3 Legitimate variants (no exception)
| Case | Statement | AWB | Facts |
|---|---|---|---|
| COD edit before OFD | NE-20261126 | NE7204109229 (SB8240) | 787.00 -> 737.00 at 26 Nov 20:56, out-for-delivery 29 Nov |
| Partial delivery | NE-20261126 | NE7204109219 (SB8245) | 3 lines, SB-BDY-001 refused; collected 50.00 + 299.00 + 379.00 = 728.00 of 1,007.00 |
| Refusal fee | NE-20261126 | NE7204109289 (SB8387) | refused, customer paid 50.00; net -22.96 shown `(٢٢٫٩٦)` |
| Exchange | NE-20261108 | NE7204107825 (SB7532, related NE7204107668) | 9 Nov, COD 160.00 |
| Exchange via ShipHub | SH-20261108 | LT513202651 (LOTUS, SB7554) | 10 Nov, COD 130.00 |
| Return pickup | NE-20261111 | NE7204107999 (SB7555) | 11 Nov, COD -279.00 |
| Return pickup via ShipHub | SH-20261115 | CP880418553 (CANAL, SB7675) | 16 Nov, COD -379.00 |
| Cash collection | NE-20261115 | NE7204108120 (SB7767) | 16 Nov, 50% deposit 5,995.00 of 10 x SB-SET-003 (11,990.00); goods ship in December (account 2300) |

### 7.4 Banks and claim (PCB opening 380,025.09 = go-live balance; closing 451,422.45)
| PCB line | Date | Amount | Narration | Expected |
|---|---|---|---|---|
| 1 | 02 Nov | +81,171.43 | `تحويل وارد من سويفت كورير - تسوية SWF-2026-09` | exact ref, clears the go-live remittance in transit |
| 2 | 03 Nov | -45,000.00 | `خصم إيجار مخزن العبور عن شهر نوفمبر 2026` | rule: system of record |
| 3 | 12 Nov | -150,000.00 | `تحويل إلى حساب الشركة لدى بنك دلتا ترست XFER-20261112` | rule: own transfer (DTB +150,000.00 same day) |
| 4 | 12 Nov | -25.00 | `عمولة تحويل XFER-20261112` | rule: bank charges |
| 5 | 16 Nov | +36,109.76 | `حوالة واردة - نايل إكسبريس للشحن` | subset-sum, unique: NE-20261104 + NE-20261108 + NE-20261111 |
| 6 | 19 Nov | +76,191.05 | `... تسوية SWF-2026-10` | exact ref, corrected net |
| 7 | 24 Nov | +28,309.38 | `حوالة واردة - نايل إكسبريس للشحن` | ambiguous: NE-20261115 and NE-20261118 both net 28,309.38 (2 solutions, waits in review) |
| 8 | 29 Nov | +39,465.50 | `حوالة واردة - نايل إكسبريس للشحن` | amount + date: NE-20261122 |
| 9 | 30 Nov | +5,325.24 | `حواله وارده - نيل اكسبرس للشحن` (typo) | leftover: NE-20261101, 18 BD after its statement date |
| 10 | 30 Nov | -150.00 | `مصاريف إدارة حساب عن شهر نوفمبر 2026` | rule: bank charges |

Brute force over the eight Nile nets (5,325.24; 10,100.69; 18,526.98; 7,482.09; 28,309.38; 28,309.38; 39,465.50;
30,383.35) and also over all remittances incl. Swift and ShipHub: line 5 has exactly 1 subset (also within +-1.00),
line 7 exactly 2. DTB: opening 134,402.35, credits SH-20261101 6,438.83 (10 Nov), XFER-20261112 150,000.00 (12 Nov),
SH-20261108 20,294.31 (17 Nov), SH-20261115 14,880.37 (24 Nov), debit 50.00 (30 Nov), closing 325,965.86.
Claim response `SWC-2026-1187`: SW40319948 ACCEPTED 906.00, SW40319970 ACCEPTED 777.00, SW40320058 REJECTED
`RTS-CONFIRMED` (claimed 2,000.00, accepted 0.00).

Go-live: 151 pending-COD items = 92,539.90 (1200), Swift Sep in transit 81,171.43 (1210), PCB 380,025.09 (1110), DTB
134,402.35 (1120), 2100 0.00, 3900 credit 688,138.77.

The held-out world keeps every business-day fact but moves the cases: DNR on 5/7/8 Oct (capped one first), rev2 AWB
added 28 Oct, the expiring overcharge on NE-20261108 (delivered 10 Nov, deadlines 4-5 BD after 2 Dec), S8 cases on
other days, variants one day shifted; other AWBs and amounts (read them from its `labels.json`).

## 8. `labels.json`
`{generator {name, formatVersion 1, seed, heldOut, effectiveSeed}, entity, dates {historyStart, cutOver, monthEnd,
businessDate, businessDateAfterAdvance}, accounts [{code, name}], counts {...}, statements [{providerCode,
statementRef, revision, statementKey, layout, fileName, role, periodStart, periodEnd, statementDate, lineCount,
codMinor, feesMinor, vatMinor, netMinor}], bankStatements [...], plantedCases [{id, category (EXCEPTION |
NO_EXCEPTION | REVISION | LAYOUT | BANK | CLAIM_RESPONSE | GO_LIVE), exceptionType, providerCode, awb, statementRef,
fileName, facts {...}}]}`. Facts use minor units (`...Minor`), ISO dates and booleans; exceptions carry
`evidenceKey`, `exposureMinor`, deadlines and BD distances; bank cases carry `expectedOutcome`
(AUTO_MATCH_EXACT_REFERENCE, AUTO_MATCH_SUBSET_SUM_UNIQUE, REVIEW_AMBIGUOUS_TWO_SOLUTIONS, AUTO_MATCH_AMOUNT_AND_DATE,
UNMATCHED_LEFTOVER_MANUAL_MATCH, RULE_SYSTEM_OF_RECORD, RULE_OWN_TRANSFER, RULE_BANK_CHARGES) and `settlesStatementKeys`.

## 9. Account codes
1110 PCB current account; 1120 DTB current account; 1150 Transfers in transit; 1200 Cash at courier; 1210 Remittance
in transit; 1300 Inventory; 1410 Input VAT pending evidence; 2100 Provider payable; 2200 Output VAT; 2300 Customer
deposits; 3900 Opening balance clearing.

## 10. Decisions
1. Exactly reproducible: `SplittableRandom` streams per purpose, name-based UUIDs, fixed POI properties, re-zipped
   OOXML, LF JSON; tested by rendering twice and hashing every file.
2. "The three older unremitted ones" = the three DNR parcels delivered 4-8 Oct: they are in the pending-COD export
   and on neither October issue.
3. Nile's 22-25 Nov period runs Sun-Wed so 1-25 Nov is 7 files and the month-end file is 26-30 Nov.
4. The second Nile overcharge in S8 is a COD-fee overcharge (double rate), the first a delivery overcharge; neither
   matches any CAIRO band, so neither is a WEIGHT_BAND_DISPUTE.
5. The rev1 fee corrections are undercharges (COD fee missing) and the amount typo is an overstatement, so rev1 raises
   no FEE_OVERCHARGE/SHORT_COLLECTION of its own.
6. S5 and S6 nets are made identical by top-up parcels and one equalizer parcel (fixed-amount `CARE-GOODWILL`
   discount); then the generator brute-forces the bank plan (unique, ambiguous, one-to-one, leftover) and adds a parcel
   to S3 if any coincidence appears.
7. Refused parcels end with one RETURNED event on the attempt day (no separate return-to-origin event); history
   (Aug-Oct) has no partials or COD changes.
8. Courier money is minor-unit integers; Shopify money is decimal strings (Shopify REST shape).
9. The new Nile layout prints order numbers in Arabic-Indic digits without `SB` to exercise the normalized order
   match; AWBs stay Latin.
10. The generator writes no contract/catalog copies into the output folder: the seed builder reads them from the
    classpath (`/seed/contracts`, `/seed/catalog`).

## 11. Self-checks (`src/test/java/app/mizan/seed/generator`, 38 tests, default and held-out)
Statements parsed back from the files foot (count, COD, fees, VAT, net) and every net = COD - fees - VAT; every
Nile/ShipHub AWB is a November shipment of that provider, once; only the three planted lines deviate from the
contracts; Swift October clears only pending-COD AWBs and omits the three DNR; rev2 = rev1 + 1 AWB, 2 fee-only
changes, 1 amount change; exactly three Swift parcels exceed lag + grace at 2 Dec; expiring deadline 1-5 BD after
2 Dec under both anchors; S8 cases read from the hard layout; PCB continuity and the brute-force subset counts (1 and
2); MT940 syntax and balance; go-live tie-out; byte-identical rendering, fixed zip times and core properties;
webhook order, unique ids and per-shipment sequences; `GeneratorMain` output equals `render`.
