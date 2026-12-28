# Mizan: product definition

> Source: the portfolio ideation workflow (28 raw ideas -> 12 concepts -> 5 judges -> 2 skeptics -> finalizer), 2026-12-14. Rank 2 of 3. This is the product brief; the build spec (docs/SPEC.md) and business case (docs/BUSINESS.md) are derived from it. Shared rules live in D:/Freelance/_shared/ (PORTFOLIO.md, AI_GATEWAY_SPEC.md, STACK_NOTES.md) and override anything here that conflicts (for example: the frontend is Vite + React, not Next.js).

## Tagline

Your couriers collected the cash. Mizan proves, to the piastre, how much they still owe you, and tracks it until it is paid back.

## Domain

E-commerce finance operations and fintech. A payout reconciliation engine on a double-entry ledger. Cash-on-delivery couriers are the first vertical; payment-provider (PSP) and bank payouts run through the same engine.

## Target customer

D2C brands and multi-channel merchants in Egypt, KSA and the UAE that ship 3k-100k orders a month through 2-5 couriers, mostly cash on delivery, on Shopify, Salla, Zid or WooCommerce. Secondary: 3PLs reconciling for many merchants. The budget owner is the CFO or finance manager (the founder at smaller brands). The alternatives today are Excel VLOOKUPs, and accounting-suite bank reconciliation that never sees courier statements.

## Problem

Couriers collect cash and remit it weekly, minus shipping, COD, return and weight-adjustment fees. Each courier uses its own XLSX/CSV layout with Arabic headers and Arabic-Indic digits, and one bank transfer covers hundreds of orders. Parcels delivered but never paid for, returns charged as deliveries, duplicate fees and wrong weight tiers hide in thousands of lines. Finance teams lose days and quietly write off what doesn't match, and nobody can say how much cash each courier is holding or for how long.

## Business model (prices are assumptions)

Two plans; the prices are assumptions and are labeled that way in BUSINESS.md. The Recovery plan has no subscription and takes 15-20% of amounts actually recovered through disputes, which makes it a zero-risk entry point. The alternative is a subscription by monthly orders: ~$79 up to 5k, ~$249 up to 30k, custom above, with EGP and SAR price books. The front door is a free leakage audit that the merchant runs locally ('docker compose up; nothing leaves your machine') or as a private engagement. AI cost is incurred once per new statement format and measured on the Proof page; after that each statement costs nothing in AI, because templates run without a model. Expansion: accounting sync (Odoo, Zoho Books, Qoyod, Wafeq), courier scorecards and benchmarks, rate shopping on the tariff engine, and financing against verified COD receivables.

## Why this project is in the portfolio

The fintech pick, and the only one that moves money and proves where it went. Its AI pattern appears nowhere else in the set: the model writes a parsing template in a closed DSL, a hierarchy of checks against independent totals (the oracle) accepts or rejects it, and from then on the template runs with no AI. The buyer is the CFO and the pitch is cash recovered, which makes it the easiest of the three to sell to Egyptian and Gulf D2C brands through a free audit. For fintech and banking hiring managers it shows a ledger whose invariants the database enforces, matching up to bounded subset-sum, hardened file ingestion, and invariant gauges that can visibly turn red. Second-highest score (7.81), uniqueness 9.

## What it proves to a hiring manager

- Money-grade correctness: an append-only double-entry ledger in BIGINT minor units. The database enforces balance with a statement-level trigger, separate DB roles make REVOKE UPDATE/DELETE actually bind, and invariants are checked by independent SQL rather than app counters.
- Algorithmic matching under budgets: ordered strategies up to meet-in-the-middle subset-sum, with candidate caps, time budgets and ambiguity detection. Every match records the rule that made it.
- Safe data pipelines: streaming XLSX/CSV ingestion that handles merged headers, Arabic-Indic digits and serial dates, and is hardened against zip bombs, XXE and CSV injection.
- AI used as an author, not an oracle: a template the model writes is verified against the statement's own totals or the bank credit, then reused at zero AI cost.
- Testing rigor without fashionable libraries: seeded, model-based randomized tests against an in-memory reference ledger that print the failing seed.
- Workflow and controls: maker-checker approvals, a dispute lifecycle that ends in recovered cash, and an audit of every decision made by a rule, a human or the AI.

## Signature features

- Onboarding a never-seen statement. Drop in a hard courier XLSX: two-row merged Arabic headers, Arabic-Indic digits, fees in parentheses, totals on a summary sheet. The offline header-synonym baseline visibly fails. The template the AI wrote is overlaid on the sheet, with every mapped header linked to its verbatim cell, and a badge names the oracle that accepted it ('summary-sheet totals match to the piastre'). The template is versioned and reused for that courier with zero AI calls. At least one seeded format has no footer at all.
- Ledger and waterfall. Every expected and actual movement is posted as balanced journals (Cash at Courier, then Fees, then In Transit, then Bank). An animated waterfall runs from COD collected to cash received, with a red 'unexplained' band, beside courier cash-aging bars (0-7, 8-14, 15-30, 30+ days).
- Matching workbench. Strategies run in order: exact keys, normalized AWB/order IDs, amount/date tolerance, then bounded subset-sum (one bank credit covering several remittance batches). When subset-sum finds more than one solution, the case goes to review and is never auto-matched. Virtualized tables sit beside a detail panel that draws connector lines for the selected match. AI proposals for leftovers appear dashed until a second person approves them; the proposer cannot approve.
- Month-end rush. One button runs concurrent ingestion, matching and allocation workers on a sandbox tenant. Three gauges, computed by independent SQL invariant queries, stay at zero: ledger imbalance, double-allocated amount and unbalanced journals. A CI test disables the balance guard in a scratch database and shows the gauges turning red.
- Dispute to recovery. Delivered-but-unremitted parcels become a typed claim. The dispute pack is a bilingual print-styled HTML page (the browser prints it to PDF) plus a CSV of evidence citing statement rows, escaped against CSV injection, sent to a simulated outbox. Uploading the courier's credit note closes the matched claims as Recovered and ticks a 'Recovered this month' counter.
- Proof page. It shows the template-onboarding eval on 8-10 generated formats (acceptance on the first try vs after one repair, and the lift over the header-synonym baseline), plus the precision and acceptance rate of AI proposals on planted leftovers. It also shows anomaly recall and precision against the generator's labels, the invariant status, and ingestion throughput for CSV and XLSX measured separately with the hardware stated.

## AI features

- Statement onboarding: the AI writes the template, an oracle verifies it. Input: the headers, at most 20 sample rows and the footer or summary-sheet region, with name, phone and address columns replaced by format-preserving tokens. Model task: claude-opus-5-5 at effort high returns a strict-JSON ParsingTemplate in a closed DSL. It contains a column map plus enums for the date format (including Excel serial dates), decimal and thousand separators (including '٫' and '٬'), digit set, sign convention (including parentheses) and footer/summary locator. There is no free-form regex (RE2/J at most). Validation: Java first canonicalizes the text: NFKC; strip U+200E, U+200F, U+061C and NBSP; unify alef and yaa forms. It then checks, on the masked copy, that every mapped header exists verbatim and every sample value re-parses to its source cell. Then the oracle hierarchy runs: (a) footer or summary-sheet totals; (b) if there are none, the parsed net sum must equal the linked bank credit and the row count must match; (c) if neither is available, COD - fees - VAT = net must hold on at least 99.5% of rows plus a 5-row human spot check; otherwise the template is marked 'unverified'. One repair round is allowed, with the failing evidence passed back. Product effect: a versioned template reused automatically. 'Template wrong' is kept separate from 'statement does not foot', and the latter becomes a claim. Mock mode replays the recorded live template for the seeded hero file, keyed by file hash and badged with model and date. Unseen uploads use the offline baseline, labeled as such.
- Proposals for leftover matches. Input: unmatched bank lines and remittance batches, plus candidate sets from SQL (amount and date windows, trigram similarity on Arabic-normalized narrations). Model task (effort medium): propose matches with a type and a reason, for example a narration with a typo that references a batch, or one batch split across two transfers with a fee netted out. Validation: Java re-checks that the IDs exist, that amounts balance after fees, and that nothing is allocated twice. Product effect: dashed proposals that only a second person can approve. Precision and acceptance rate are reported on the Proof page, and the seed contains leftovers that genuinely need semantic evidence.
- Dispute copy written into slots. Input: claim facts held by Java. Model task (effort low): fill a fixed bilingual section schema (subject, finding, request, closing) using only whitelisted placeholders such as {claim_total}, {parcel_count}, {statement_ref} and {due_date}. Validation rejects any of these in the model's text: ASCII digits, Arabic-Indic digits (U+0660-0669), Extended Arabic-Indic digits (U+06F0-06F9), currency words and symbols, numbers spelled out in Arabic or English (checked against a lexicon), quantifiers the evidence does not support, and unknown placeholders. Product effect: Java renders every amount, count, AWB and date from the ledger, so the letters are persuasive and numerically exact.

## Backend showcase

- Generator first. A deterministic seeded generator is the single source of truth. Each courier format is a declarative FormatSpec, the inverse of a ParsingTemplate; it renders CSV/XLSX with literal footer values and doubles as eval ground truth. Planted anomalies carry labels. The seed has 8-10 formats; [P1] 200k-row benchmark files are generated on demand, outside the default seed.
- Ledger. Amounts are BIGINT minor units plus an ISO-4217 currency (3-decimal currencies supported). Postings are append-only and corrected only by reversal. Each batch of journals is inserted with one INSERT ... SELECT FROM unnest(...) statement, because a JDBC batch is many statements. A statement-level AFTER INSERT trigger over the transition table checks balance per journal and currency in O(n), instead of deferred per-row checks that re-sum the journal for every row. Separate migration-owner and app roles make REVOKE UPDATE, DELETE bind. Balances can be queried as of any date, and cash aging is computed from balances, not status flags.
- Ingestion. SHA-256 file dedupe makes re-ingesting a file a no-op. XLSX is streamed with the POI event API in two passes (first sample and locate, then read the data), with merged-region handling and both the 1900 and 1904 date systems. Rows are COPY-loaded into staging. Hardening: POI ZipSecureFile limits, size caps, XXE-safe parsers and CSV-injection escaping on every export, all documented in SECURITY.md. [P1] An Idempotency-Key with a stored fingerprint (file SHA-256 plus request parameters; the same key with a different body returns 422), and the 200k-row benchmark.
- Matching as ordered strategies (a sealed interface plus a pattern switch). Meet-in-the-middle subset-sum works over minor units, caps candidates at about 24-30 and has a time budget. It keeps searching for a second solution, so ambiguous cases go to review. Unique constraints on allocation rows mean money is never matched twice. Every match stores its strategy, rule and actor (RULE, HUMAN or AI, with model and prompt version).
- Controls. A maker-checker queue uses SELECT ... FOR UPDATE SKIP LOCKED, and method-level security stops the proposer from approving. Case edits use ETag/If-Match, and every decision is audited. SSE progress events drive the waterfall, with a demo pacing flag so the shrinking gap is visible.
- Seeded model-based tests instead of jqwik. JUnit 6 parameterized tests run 1,000 seeded random sequences of postings, reversals, matches and allocations against a simple in-memory reference ledger and print the failing seed. Invariants: journals balance; nothing is double-allocated; waterfall bands sum to the total; re-ingesting the same file is a no-op. The repo also includes the shared AI gateway and the RLS sandbox tenants, and pseudonymizes PII at ingestion, before any AI call.

## Frontend wow moments

- The upload moment: the AI column map overlays the Arabic spreadsheet, header chips link to their verbatim cells, and the baseline's red failure sits beside the green oracle badge.
- An animated money waterfall whose red 'unexplained' band visibly shrinks as matching runs, paced over SSE. Click any band to drill down to orders.
- The workbench detail panel draws connector lines from a bank credit to its batches to its orders. Dashed AI proposals turn solid on approval, and keyboard approve/reject works over virtualized tables.
- Month-end rush panel: throughput counters climb while three invariant gauges stay pinned at zero.
- A print-styled bilingual dispute pack (the browser shapes the Arabic correctly) and a 'Recovered this month' counter that ticks when the credit note lands.
- Courier cash-aging bars and a money-journey timeline for each order: the screenshot a CFO forwards.

## 60-second demo script

0-8s: One-click login as a fictional Cairo skincare brand. The header shows the unexplained gap and the cash held by couriers (seeded values), and the waterfall animates. 8-24s: Drag in a never-seen courier XLSX with merged Arabic headers, Arabic-Indic digits and totals on a summary sheet. The offline baseline fails in red. The template the AI wrote overlays the sheet with the badge 'Oracle: summary-sheet totals match to the piastre', and the lines post to the ledger. 24-38s: Auto-match runs and the red band shrinks. One bank credit resolves to three remittance batches via subset-sum and its connector lines draw. Two dashed AI proposals (an Arabic narration with a typo, a split transfer with a netted fee) are approved by the second user with the keyboard and turn solid. 38-46s: Month-end rush: workers hammer the ledger while 'ledger imbalance', 'double-allocated' and 'unbalanced journals' stay at 0. 46-54s: Disputes: a claim for delivered-but-unremitted parcels opens as a bilingual pack with a CSV of cited statement rows, and is sent to the simulated outbox. 54-60s: Upload the courier's credit note. The claims close as Recovered, 'Recovered this month' ticks up, and the video ends on the Proof page.

## Scope tiers and explicit cuts

- P1, only after the Playwright gate is green: deploying the hosted demo (first item); one courier rate-card audit (an effective-dated tariff with a per-courier rounding mode and level, plus a contract tolerance, with planted overcharges well above it); Idempotency-Key fingerprints on the ingestion API; the 200k-row CSV/XLSX benchmark.
- P2: a PSP payout CSV added as one more seeded source through the same remittance schema (no new flow); courier scorecards; a shareable audit report as a print view; root-cause clustering; template-eval formats beyond about 10.
- Cut: PDF courier and bank statements; contract-to-tariff extraction; classification of courier replies; superseding re-issued statements; period-close locks; Message Batches; server-side PDF generation; live bank, PSP or accounting integrations; jqwik.

## Risks and mitigations

- Many real exports have no footer, so a footer-only oracle would refuse the client's own file. Mitigation: the oracle hierarchy (summary sheet, then bank credit, then the per-row identity plus a spot check, else 'unverified'), at least one seeded format with no footer, and the accepting oracle shown on every template.
- Mock mode hides the AI, because the baseline already parses everything. Mitigation: a hard seeded file that the baseline visibly fails, with the recorded live template replayed by file hash and badged. The baseline handles only unseen uploads, and is labeled.
- Ledger enforcement kills ingestion performance: deferred per-row checks that re-sum the whole journal are O(n^2). Mitigation: single-statement journal inserts with a statement-level transition-table trigger, and benchmarks published per format with the hardware stated.
- Subset-sum explodes, or picks a wrong match that still looks proven. Mitigation: candidate caps, a time budget, a search for a second solution, review for ambiguous cases, and the strategy recorded on every match.
- Rounding noise buries real overcharges in the tariff audit. Mitigation (P1): a rounding mode and level per courier plus a contract tolerance, and flags only beyond the tolerance.
- XLSX traps: formula footers with no cached values, serial dates, invisible bidi marks, and merged-cell ranges stored after the row data. Mitigation: the generator writes literal footers; two-pass streaming; canonicalization before any verbatim comparison.
- Privacy of the lead magnet (Egypt's PDPL, Law 151/2020; Saudi PDPL). Mitigation: the hosted demo accepts only synthetic sample files, shows a 'do not upload customer data' notice and auto-deletes uploads. The real audit runs locally. PII is masked before any AI call, and verification runs on the masked copy.
- Unsafe templates and overclaiming. Mitigation: a closed DSL built from enums (RE2/J at most) rules out ReDoS. Describe the feature as 'an AI-written mapping, verified by an oracle, then run with no AI', not as a compiler.
- Numbers leak into AI copy as words. Mitigation: the slot schema plus a bilingual validator for digits, currency and number words.
- Gauges that can never turn red prove nothing. Mitigation: independent SQL invariant queries, plus a CI test that breaks the guard and shows red.
- COD is unfamiliar to global reviewers. Mitigation: the README's first line reads 'payout reconciliation engine; COD couriers are the first vertical', followed by a one-sentence COD explainer. The leakage percentage is labeled a hypothesis.
- Synthetic data feels fake. Mitigation: realistic generator parameters (real Egyptian governorates, 10-25% returns, weekly remittance cadence, fictional courier names) and labeled anomalies.

## Appendix: skeptic critiques (already applied above; read for the reasoning)

### Skeptic 1: verdict keep_with_changes

Problems found:
- The hero oracle assumes footer totals, and many courier exports are raw portal dumps with no footer: the totals sit on a summary sheet, in the remittance email, or nowhere. 'Reconciles to the piastre' then fails on the most common real format, and a client who uploads one sees the flagship feature refuse their own file.
- Mock mode as specified hides the hero. If the header-synonym matcher handles the seeded formats offline, a recruiter without an API key never sees AI onboard a format. And if the baseline already parses the seeded files, the AI's lift is invisible exactly where it should be obvious.
- jqwik clashes with the build method. The grafted 'jqwik property tests written before the money code' would live in agent-built repos. jqwik is in maintenance mode, and from version 1.10 (current 1.10.2) its maintainer added an Anti-AI Usage Clause saying the library is not meant to be used by AI coding agents. The engine also prints an agent-directed banner into the stdout of every test run. Using it goes against the author's stated wish and adds noise to the agents' test-feedback loop.
- Scope. Four heavy cores (format onboarding, matching plus workbench, ledger plus waterfall, rate-card audit -> disputes -> recovery) start at feasibility 6.0. The refinements then add a PSP-plus-bank source, a template eval over 15-20 formats, a shareable audit PDF, a month-end rush with gauges, fingerprinted idempotency, courier scorecards and animated match lines.
- Privacy of the lead magnet. Order exports and courier statements carry customer names, phones and addresses. A CFO will not upload them to a portfolio server, and the developer should not hold them (Egypt's PDPL, Law 151/2020; Saudi PDPL). The sample rows sent to the model for template inference carry the same PII.
- Template safety and overclaiming. A model-authored template that may contain free-form regex (for footer detection, AWB normalization or number formats) is a ReDoS risk on a 200k-row file. Calling it 'AI as a compiler' also oversells what is really a column-mapping DSL, and a skeptical AI lead will say so.
- The numbers-free copy validator has a hole. Banning digits and currency symbols does not stop spelled-out amounts or counts ('سبعة وثلاثون طردًا', 'thirty-seven parcels'), or quantifiers such as 'all' or 'most' that the evidence pack contradicts.
- The AI leftover proposals can look redundant. If deterministic rules can solve the seeded leftovers, reviewers will ask why the matcher didn't, and nothing guarantees the seed contains cases where semantic evidence is genuinely needed.
- Fintech reviewers will probe the proofs. Gauges fed by application counters are tautological: a reading of 0 proves nothing unless the gauge can turn red. File handling is also unaddressed: XLSX zip bombs, XXE, and CSV/formula injection in the evidence CSVs sent to couriers, whose cells are copied from statement text.

Required changes:
- Use an oracle hierarchy and show which oracle accepted each template:
  (a) footer or summary-sheet totals when present;
  (b) otherwise the matching bank remittance credit, where the sum of parsed net amounts must equal the transfer amount;
  (c) otherwise the per-row identity COD - fees - VAT = net on at least 99.5% of rows, plus a 5-row human spot check.
  Seed at least one footer-less format.
- Mock mode replays recorded real outputs for the seeded hero inputs. Seed one hard, never-seen courier file: two-row merged Arabic headers, Arabic-Indic digits, fees in parentheses, totals on a summary sheet. The header-synonym baseline visibly fails it, and the recorded claude-opus-5-5 template passes. The replay is keyed by file hash and badged 'recorded live response, <date>'. The baseline serves only unseen uploads, labeled 'offline baseline'.
- Drop jqwik. Write the money invariants as seeded, randomized model-based tests: JUnit parameterized tests fed by a seeded generator (in-house, or Instancio if it runs on the JUnit 6 platform). The tests apply random sequences of postings, reversals, matches and allocations, compare the result against a simple in-memory reference ledger, and print the seed on failure. The rigor is the same, and it is arguably a stronger interview story.
- Tier the scope:
  - P0: never-seen file -> AI template -> oracle -> ledger postings -> auto-match including subset-sum -> workbench with AI proposals and maker-checker -> waterfall gap shrinking -> month-end rush with the zero gauges -> dispute pack for delivered-but-unremitted parcels -> a credit-note upload closes the claims as recovered.
  - P1: the rate-card overcharge audit, idempotency fingerprints, the 200k-row benchmark.
  - P2: the PSP/bank source (added as data through the same generic source abstraction, not as a new flow), courier scorecards, a shareable audit report (an HTML print view before any PDF), root-cause clustering, and template-eval formats beyond about 8.
- Make the funnel privacy-safe. The hosted demo accepts only synthetic sample files, shows a 'do not upload customer data' notice and auto-deletes uploads. The real audit is either 'run it locally: docker compose up, nothing leaves your machine' or a private engagement. Pseudonymize name, phone and address columns at ingestion with format-preserving tokens before any AI call.
- Close the template DSL. Use enums for date formats, separators, digit sets, sign conventions and footer locators, with no free-form regex (or RE2/J only, which runs in linear time). Describe the feature as 'an AI-authored mapping, verified by an oracle, then run with no AI'.
- Write dispute copy as structured slots. The model fills a fixed section schema whose text may contain only whitelisted placeholders. The validator rejects digits in both scripts, currency tokens, and number words from an Arabic/English lexicon. Java then renders every figure from the ledger.
- Seed leftovers that genuinely need semantics: Arabic bank narrations with typos that reference remittance batches, and one batch split across two transfers with a fee netted out. Report AI proposal precision and acceptance rate on the AI Quality panel.
- Make the zero gauges falsifiable. Compute them from independent SQL invariant queries rather than app counters, and add a test that disables the deferred balance trigger and shows them turn red. Harden ingestion and exports cheaply: POI ZipSecureFile limits and size caps, XXE-safe parsing, and CSV-injection escaping on every export. List these measures in a short SECURITY.md.

### Skeptic 2: verdict keep_with_changes

Problems found:
- Scope is 3+ agent-days. The real critical path is the seeded data generator, not the ledger: orders, courier statements in several layouts, bank lines, and planted anomalies with ground truth.
- The footer-total oracle is a demo assumption. Many real courier exports have no footer: the totals sit on a summary sheet, or the bank credit is the only total. A footer mismatch can also mean the courier's own statement does not foot, which is itself a leakage finding, not a bad template.
- XLSX traps:
- Footers written as SUM() formulas by POI or openpyxl have no cached values, so a SAX reader sees empty totals.
- Excel serial dates (1900/1904) and the Arabic separators '٫' and '٬' need handling.
- Invisible RLM/LRM/ALM/NBSP characters in Arabic headers defeat 'verbatim' header checks.
- mergeCells comes after sheetData, so merged headers are not available in a single streaming pass.
- '200k rows in under 10 s' is plausible for CSV and unproven for XLSX.
- The ledger enforcement as specified is a performance trap. PostgreSQL constraint triggers must be AFTER ROW, so a deferred per-row balance check on statement-sized journals (thousands of postings) re-sums the journal for every row at commit, which is O(n^2) and kills the ingestion benchmark. 'UPDATE/DELETE revoked' is void if the app connects as the table owner.
- Rounding will produce false positives. COD %, 14% VAT on fees, and line- vs invoice-level rounding differ per courier. Without per-contract rounding rules and tolerances, the rate-card audit raises thousands of 1-piastre 'overcharges' and buries the planted anomalies.
- Subset-sum can be ambiguous. Round remittance amounts give several equal-sum subsets, so taking the first solution creates deterministic, 'proven' but wrong matches.
- jqwik 1.10.x is still built on JUnit Platform 1.x while Boot 4 manages JUnit 6, and its release notes explicitly discourage use by AI coding agents. 'Property tests before money code' will stall on a platform conflict.
- Arabic PDFs (leakage audit, dispute packs) produced by Java PDF or HTML-to-PDF libraries need extra bidi and shaping wiring and still render poorly. That failure shows up in the demo.
- Match lines drawn between two virtualized tables break, because off-screen rows are not in the DOM and the lines tear on scroll.
- A 'no digits' validator misses Arabic-Indic and Extended Arabic-Indic digits and spelled-out numbers ('سبعة وثلاثين', 'thirty-seven'). AWB IDs and dates also contain digits, so naive rules either leak numbers or reject every draft.
- Several features add hidden state for little demo value: the PSP payout domain (charges, refunds, payouts), superseding re-issued statements (reversal journals), period-close locks, courier-reply classification, and Message Batches (asynchronous, so not demoable).
- Live-mode onboarding sends sample rows containing customer names, phones and addresses to the API. Quote-and-verify conflicts with pseudonymization unless the verification runs on the masked copy.
- Auto-matching about 5k lines takes roughly 2 s, which is too fast to watch, so the 'gap shrinks live' moment needs deliberate pacing.

Required changes:
- Freeze the core:
  - Inputs: courier statements (CSV and XLSX), a bank CSV and the order export.
  - Engine: the ledger, AI template onboarding with the oracle, matching (exact, normalized, tolerance, bounded subset-sum), and one courier tariff audit.
  - Workflow and UI: AI leftover proposals with maker-checker, an Arabic/English dispute pack (HTML plus CSV evidence), the waterfall and aging charts, and the Proof page.
  Move to the roadmap: the PSP source (or add it only as one more seeded format mapped into the same remittance schema), PDF statements, contract-to-tariff, reply classification, superseding statements, period close and Message Batches.
- Build the deterministic generator first, as the single source of truth. Each courier format is a declarative format spec (the inverse of a ParsingTemplate) that doubles as eval ground truth, and every planted anomaly gets a label. The Proof page shows the engine's anomaly recall and precision. Use 8-10 formats rather than 15-20, and generate the 200k-row benchmark files on demand, outside the default seed.
- Use an oracle hierarchy:
  - If the statement has footer totals, check against them.
  - Otherwise, check the per-row identity (COD - fees - VAT = net), check that the net sum equals the linked bank credit, and check the row count.
  - Otherwise, mark the template 'unverified' for a human to confirm.
  Separate 'template wrong' from 'statement does not foot', and raise the latter as a claim.
- XLSX:
  - Generated footers hold literal values, not formulas.
  - Read in two streaming passes (head/tail sample, then data), or use a streaming reader that supports merged regions.
  - Handle serial dates and Arabic separators.
  - Canonicalize text before any verbatim comparison: NFKC, strip U+200E/U+200F/U+061C/NBSP, unify alef and yaa variants.
  - Benchmark CSV and XLSX separately with hardware specs, and publish what is measured.
- Ledger: insert each journal's postings in a single statement, and enforce balance with a statement-level AFTER INSERT trigger over a transition table (or inside a posting function). Run an invariant query in CI and on the Proof page. Separate the migration-owner and app roles so that REVOKE UPDATE, DELETE actually binds. Store amounts as BIGINT minor units plus currency.
- Tariffs carry a rounding mode and level (line or invoice) per courier, plus a contract tolerance. The audit flags only differences beyond the tolerance, and planted anomalies sit well above it.
- Subset-sum: cap candidates at about 24-30 with a time budget. Keep searching for a second solution; ambiguous cases go to review and are never auto-matched. Store the strategy and rule that produced every match.
- Drop jqwik. Use JUnit 6 parameterized tests over 1,000 seeded random operation sequences that print the failing seed. Cover these invariants: journals balance, nothing is double-allocated, waterfall bands sum to the total, and re-ingesting the same file is a no-op.
- Reports and dispute packs are print-styled HTML pages; browser print-to-PDF gives correct Arabic shaping. No server-side PDF in v1.
- Workbench: keep the tables virtualized and add a detail panel that draws connector lines only for the selected match (bank credit to batches to orders). Lines are dashed for AI proposals until the checker approves. Drive the waterfall animation from SSE progress events, with a demo pacing flag so the shrinking gap is visible.
- Dispute copy contains only slots. The validator rejects ASCII, Arabic-Indic (U+0660-0669) and Extended Arabic-Indic (U+06F0-06F9) digits, currency words, and spelled-out numbers in both languages. Java fills every amount, count, AWB and date.
- AI onboarding sends headers plus at most 20 sample rows, with phone, name and address columns masked by pattern, and quote-and-verify runs on the masked copy. The Idempotency-Key fingerprint is the file's SHA-256 plus the request parameters. The month-end rush runs against a scratch schema, and its gauges are the invariant SQL queries.
