/** PRODUCT 11, R3 acceptance tour, verbatim: steps 1-4 are the mock run, 5-7 the off run (tests/tour-steps.spec.ts). */
export const R3_STEPS = [
  '1. The hard layout\'s baseline fails. "Draft with AI" replays the badged fixture; the mapper shows header chips on verbatim cells and the oracle that accepted the template. Activate it.',
  '2. "Suggest matches" shows two dashed suggestions with highlighted Arabic evidence (a batch named in a narration, a payer alias) and one struck-through suggestion with the validator\'s reason. The finance manager approves the two with the keyboard.',
  '3. The trace drawer shows the mock call, its fixture provenance and the validator events.',
  '4. On the Proof page the gauges read zero. Run the month-end rush; the gauges stay at zero. The benchmark, detector, eval and AI-spend tables render, with mock spend excluded from real spend.',
  '5. No AI controls are rendered, `/api/meta/ai` returns `off`, AI endpoints answer 404, and no `ai_call` row is written. In the mock stack, switching the tenant flag off makes them answer 409 `ai-disabled`.',
  '6. The same hard file goes through the manual mapper. Its template parses the hero file to the same canonical statement-lines hash as the AI template and passes the same oracle tier.',
  '7. The leftovers are matched through the candidate finder.',
] as const
