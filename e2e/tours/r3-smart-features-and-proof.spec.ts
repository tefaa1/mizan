import { expect, test, type Locator, type Page } from '@playwright/test'
import {
  aiRun,
  allocatedItems,
  api,
  approveMatchWithKeyboard,
  assertAiOff,
  axeCheck,
  bankLineId,
  closeOverlays,
  eventually,
  expectAiMode,
  expectAuthoredReplays,
  expectEventOrder,
  expectNoAiControls,
  expectNoTenantAiControls,
  expectState,
  field,
  heroExpected,
  importFile,
  invariantViolations,
  mapNileHardLayout,
  num,
  openDemo,
  openSse,
  present,
  qualifier as q,
  R3_STEPS,
  refusal,
  responseOf,
  ROUTES,
  rows,
  rushFigure,
  SAMPLE_FILES,
  SHELL,
  shot,
  sseData,
  str,
  switchPersona,
  uploadBankStatement,
  uploadImport,
  waitForHardStatement,
  type BankLine,
  type ImportTemplate,
  type Json,
  type MatchCandidates,
  type MatchGroup,
  type MizanApi,
} from '../support/index'

// PRODUCT 11 "Acceptance tour: e2e/tours/r3-smart-features-and-proof.spec.ts", detailed by docs/spec/r3.md section 11.
// @mock runs on the stack with APP_AI_MODE=mock (hand-authored fixtures), @off on the AI-off stack; scripts/demo-gate.sh
// picks the group. @record is the owner's: scripts/ai-record.sh runs the same clicks against a live model.
//
// Test ids: web/src/features/{ai,intake,banking,proof}/TESTIDS.md.
const S = {
  ai: {
    badge: 'ai-badge',
    drawer: 'ai-trace-drawer',
    provenance: 'ai-trace-provenance',
    event: 'ai-trace-event',
    usageTable: 'ai-usage-table',
    usageSummary: 'ai-usage-summary',
    tenantSwitch: 'ai-tenant-switch',
    /** A data row of the kit's DataTable. */
    usageRow: 'tr[data-row-id]',
    usageTab: 'ai-tab-usage',
    nav: 'nav-ai',
  },
  mapper: {
    openMapper: (fileId: string) => `imports-map-${fileId}`,
    state: (fileId: string) => `imports-state-${fileId}`,
    draft: 'intake-ai-draft-button',
    banner: 'intake-ai-proposal-banner',
    oracle: 'intake-ai-oracle',
    chip: 'intake-mapper-binding-chip',
    activate: 'mapper-activate',
  },
  workbench: {
    line: (lineId: string) => `workbench-line-${lineId}`,
    leftovers: 'workbench-filter-leftover',
    /** UNMATCHED and PROPOSED lines: a leftover with a valid suggestion is PROPOSED and leaves the Leftovers list. */
    open: 'workbench-filter-open',
    /** The checkbox that puts a leftover into the batch. */
    pick: (lineId: string) => `banking-ai-select-${lineId}`,
    suggest: 'banking-ai-suggest-button',
    suggestion: 'banking-ai-suggestion',
    evidence: 'banking-ai-evidence',
    explanation: 'banking-ai-explanation',
    rejection: 'banking-ai-rejection',
    /** Limits "Claim next" to AI proposals (`claim-next?actorKind=AI`). */
    aiQueue: 'workbench-queue-ai-only',
    claimNext: 'workbench-claim-next',
    approve: 'workbench-approve',
    candidate: (openItemKey: string) => `workbench-candidate-${q(openItemKey)}`,
    propose: 'workbench-propose',
    alternative: '[data-testid^="workbench-alternative-"]',
    resolve: '[data-testid^="workbench-resolve-"]',
  },
  proof: {
    gauges: '[data-testid^="proof-invariant-"]',
    start: 'proof-rush-start',
    result: 'proof-rush-result',
    sections: ['proof-tour-matrix', 'proof-benchmarks', 'proof-rush', 'proof-detectors', 'proof-forecast', 'proof-ai-evals', 'proof-ai-spend'],
    detectors: 'proof-detectors',
    forecast: 'proof-forecast',
    mockExcluded: 'proof-ai-spend-mock-excluded',
  },
} as const

const AI_USAGE = '/app/ai'
/** r3.md 5.8. */
const PCB_DECEMBER = 'pcb-statement-2026-12-02.xlsx'
const REMIT = (statement: string) => `REMIT:NILE:${statement}`

/** Uploads the hard file (R1 step 6): the baseline fails and no stored template fits; then opens the mapper. */
async function openHardFileInMapper(page: Page, mz: MizanApi): Promise<string> {
  const fileId = await uploadImport(page, mz, SAMPLE_FILES.nileHardLayout)
  const detail = await eventually(() => importFile(mz, fileId), (candidate) => candidate.file?.state === 'NEEDS_MAPPING', {
    message: 'the hard file to wait for a mapping',
  })
  expect(detail.file?.templateId ?? null, 'no stored template fits the new layout').toBeNull()
  await expectState(page.getByTestId(S.mapper.state(fileId)), 'NEEDS_MAPPING')
  await page.getByTestId(S.mapper.openMapper(fileId)).click()
  await expect(page.getByTestId('mapper-grid')).toBeVisible()
  return fileId
}

/** Presses "Draft with AI" and waits for the draft to end; returns the run's correlation id. */
async function draftWithAi(page: Page, mz: MizanApi, fileId: string, timeout?: number): Promise<{ correlationId: string; state: string }> {
  const asked = await responseOf<Json>(page, 'POST', `/api/import-files/${fileId}/template-draft`, () => page.getByTestId(S.mapper.draft).click(), {
    expectStatus: 202,
  })
  const ended = await eventually(() => importFile(mz, fileId), (detail) => ['DRAFTED', 'FAILED'].includes(String(field(detail, 'aiDraft.state'))), {
    message: 'the AI draft to end',
    timeout,
  })
  return { correlationId: str(asked.data, 'correlationId'), state: str(ended, 'aiDraft.state') }
}

async function activateTemplate(page: Page): Promise<ImportTemplate> {
  const activated = await responseOf<ImportTemplate>(page, 'POST', /^\/api\/templates\/[^/]+\/activate$/, () => page.getByTestId(S.mapper.activate).click())
  expect(activated.data.state).toBe('ACTIVE')
  return activated.data
}

/** Selects `lines` among the leftovers, presses "Suggest matches" and waits until each line has its answer. */
async function suggestMatches(page: Page, mz: MizanApi, lines: readonly BankLine[], timeout?: number): Promise<{ correlationId: string; lines: Json[] }> {
  await page.goto(ROUTES.workbench)
  await page.getByTestId(S.workbench.leftovers).click()
  for (const line of lines) await page.getByTestId(S.workbench.pick(bankLineId(line))).click()
  const asked = await responseOf<Json>(page, 'POST', '/api/bank-lines/suggest-matches', () => page.getByTestId(S.workbench.suggest).click(), {
    expectStatus: 202,
  })
  const correlationId = str(asked.data, 'correlationId')
  const answered = await eventually(
    async () => {
      const found = await Promise.all(
        [...new Set(lines.map((line) => line.statementId))].map((statementId) => mz.get<Json>('/api/bank-lines', { query: { statementId, limit: 200 } })),
      )
      const all = found.flatMap((body) => rows(body, 'items'))
      return lines.map((line) => all.find((candidate) => candidate.id === line.id) ?? {})
    },
    (found) => found.every((line) => field(line, 'aiSuggestion.correlationId') === correlationId),
    { message: 'every selected line to have its suggestion', timeout },
  )
  return { correlationId, lines: answered }
}

const suggestionState = (line: Json) => String(field(line, 'aiSuggestion.state'))

/** Cells named by a chip's `data-cells` ("G1,G2" or a JSON array), as the kit grid's `data-pos`. */
async function cellsOfChip(grid: Locator, chip: Locator): Promise<Locator[]> {
  const names = ((await chip.getAttribute('data-cells')) ?? '').match(/[A-Z]+\d+/g) ?? []
  return names.map((name) => {
    const [, letters, row] = /^([A-Z]+)(\d+)$/.exec(name) as RegExpExecArray
    const column = [...letters].reduce((index, letter) => index * 26 + letter.charCodeAt(0) - 64, 0) - 1
    return grid.locator(`[data-pos="${Number(row) - 1}:${column}"]`)
  })
}

const words = (text: string | null) => (text ?? '').replace(/[\u200e\u200f\u061c\u2066-\u2069]/g, '').replace(/\s+/g, ' ').trim()

// ---------------------------------------------------------------------------------------------------------------

/**
 * What the rush must show. Correctness always fails the tour: everything processed, nothing failed, no violation, no hole
 * in the samples. The lag targets fail it too, except with RUSH_SPEED=report (the CI workflow): a shared runner's speed
 * carries no verdict, so a missed target becomes a warning on the run instead.
 */
function expectRush(figures: unknown) {
  const all = `the rush: ${JSON.stringify(figures)}`
  expect(field(figures, 'bankFilePublished'), all).toBe(true)
  expect(rushFigure(figures, 'events'), all).toBeGreaterThan(0)
  expect(rushFigure(figures, 'processed'), all).toBe(rushFigure(figures, 'events'))
  for (const key of ['failedWebhooks', 'deadJobs', 'failedEvents', 'invariantViolationsMax']) expect(rushFigure(figures, key), `${key}, ${all}`).toBe(0)
  expect(rushFigure(figures, 'maxSampleGapMs'), all).toBeLessThanOrEqual(5_000)
  const slow = ([['numberingLagMaxSeconds', 5], ['chainerLagMaxSeconds', 10]] as const).filter(([key, target]) => rushFigure(figures, key) > target)
  if (process.env.RUSH_SPEED === 'report') {
    for (const [key, target] of slow) console.log(`::warning title=Month-end rush speed::${key} ${rushFigure(figures, key)} s, target ${target} s (reported only on a shared runner)`)
    return
  }
  expect(slow, `lag targets missed, ${all}`).toEqual([])
  expect(field(figures, 'pass'), all).toBe(true)
}

test.describe('R3 with AI in mock mode', { tag: '@mock' }, () => {
  test.beforeAll(({ request }) => expectAiMode(request, 'mock'))

  test('R3: smart features and proof, replayed fixtures', { tag: ['@tour', '@r3'] }, async ({ page }) => {
    test.setTimeout(20 * 60_000)
    const mz = api(page)
    let hardFileId!: string
    let analystId: string | undefined
    let november!: (lineNo: number) => Promise<BankLine>
    let december!: (lineNo: number) => Promise<BankLine>
    let fixtureSetVersion!: string

    await test.step('The landing page and /api/meta/ai say that AI answers are replayed', async () => {
      const meta = await (await page.request.get('/api/meta/ai')).json()
      expect(meta).toMatchObject({ mode: 'mock', model: 'claude-opus-5-5', effortDefaults: { templateDraft: 'high', matchSuggest: 'medium' } })
      fixtureSetVersion = str(meta, 'fixtureSetVersion')
      expect(fixtureSetVersion).toMatch(/^[0-9a-f]{12}$/)
      await page.goto(ROUTES.landing)
      await expect(page.locator('[data-ai-admin]').filter({ hasText: 'AI: demo replay' }).first()).toBeVisible()

      analystId = (await openDemo(page, 'analyst', { scenario: 'going-live' })).user?.id
      const signedIn = await mz.get<Json>('/api/meta/ai')
      expect(signedIn.tenantEnabled, 'the demo tenant has AI on').toBe(true)
      expect([field(signedIn, 'features.templateDraft.enabled'), field(signedIn, 'features.matchSuggest.enabled')]).toEqual([true, true])
    })

    await test.step(R3_STEPS[0], async () => {
      const hero = await heroExpected()
      hardFileId = await openHardFileInMapper(page, mz)
      const draft = await draftWithAi(page, mz, hardFileId)
      expect(draft.state, 'the AI draft').toBe('DRAFTED')

      const { calls, events } = await aiRun(mz, draft.correlationId)
      expect(calls.map((call) => call.outcome)).toEqual(['REJECTED_BY_VALIDATOR', 'OK'])
      expectAuthoredReplays(calls)
      const validator = (name: string, passed: boolean) => (event: Json) =>
        event.kind === 'VALIDATOR' && field(event, 'payload.name') === name && field(event, 'payload.passed') === passed
      const kind = (value: string) => (event: Json) => event.kind === value
      expectEventOrder(events, [
        { name: 'input received', match: kind('INPUT_RECEIVED') },
        { name: 'prompt built', match: kind('PROMPT_BUILT') },
        { name: 'turn 1', match: kind('MODEL_TURN_STARTED') },
        { name: 'answer 1', match: kind('MODEL_OUTPUT') },
        { name: 'samples_parse fails', match: validator('samples_parse', false) },
        { name: 'turn 2', match: kind('MODEL_TURN_STARTED') },
        { name: 'answer 2', match: kind('MODEL_OUTPUT') },
        { name: 'samples_parse passes', match: validator('samples_parse', true) },
        { name: 'the oracle passes', match: validator('oracle', true) },
        { name: 'drafted', match: (event) => event.kind === 'STATE_TRANSITION' && field(event, 'payload.to') === 'DRAFTED' },
      ])

      const drawer = page.getByTestId(S.ai.drawer)
      await expect(drawer).toBeVisible()
      await expect(drawer.getByTestId(S.ai.badge).first()).toContainText(/hand-authored fixture/i)
      await expect(drawer.locator('[data-rejected="true"]').filter({ hasText: '٢٢٫٩٦' }).first(), 'the struck-through validator event').toBeVisible()
      await page.keyboard.press('Escape')
      await expect(drawer).toBeHidden()

      await expect(page.getByTestId(S.mapper.banner)).toBeVisible()
      await expect(page.getByTestId(S.mapper.oracle)).toContainText(/summary sheet totals/i)
      const grid = page.getByTestId('mapper-grid')
      const chips = page.getByTestId(S.mapper.chip)
      await expect(chips.first()).toBeVisible()
      for (const chip of await chips.all()) {
        const cells = await cellsOfChip(grid, chip)
        expect(cells.length, 'a header chip names its cells').toBeGreaterThan(0)
        for (const cell of cells) expect(words(await chip.textContent()), 'the chip quotes the cell verbatim').toContain(words(await cell.textContent()))
      }
      await axeCheck(page, 'mapper-ai-draft')
      await shot(page, 'ai-template-draft')

      const preview = field(await importFile(mz, hardFileId), 'lastPreview')
      expect({ canonicalLinesSha256: field(preview, 'canonicalLinesSha256'), oracleMethod: field(preview, 'oracle.method') }, 'the AI template').toEqual(hero)

      const template = await activateTemplate(page)
      expect([field(template, 'source'), field(template, 'authorId')], 'a template drafted by AI, activated by the analyst').toEqual(['AI_DRAFT', analystId])
      await waitForHardStatement(mz, hardFileId)
      expect((await aiRun(mz, draft.correlationId)).calls, 'no AI call after activation').toHaveLength(2)
    })

    await test.step(R3_STEPS[1], async () => {
      november = await uploadBankStatement(page, mz, SAMPLE_FILES.pcbNovember)
      december = await uploadBankStatement(page, mz, PCB_DECEMBER)
      expect((await december(3)).state, 'the bank fee is categorized by its rule').toBe('CATEGORIZED')
      const batch = [await november(7), await november(9), await december(1), await december(2)]
      const run = await suggestMatches(page, mz, batch)
      expect(run.lines.map(suggestionState)).toEqual(['REJECTED', 'VALID', 'VALID', 'NONE'])

      await expect(page.getByTestId(S.ai.drawer)).toBeVisible()
      await closeOverlays(page)
      await page.getByTestId(S.workbench.open).click()
      const suggestions = page.getByTestId(S.workbench.suggestion)
      const valid = suggestions.and(page.locator('[data-state="valid"]'))
      await expect(valid).toHaveCount(2)
      for (const [text, quotes] of [
        ['NE-20261101', ['نيل اكسبرس']],
        ['NE-20261126', ['18-19 نوفمبر', '26-30 نوفمبر']],
      ] as const) {
        const row = valid.filter({ hasText: text })
        await expect(row, `the suggestion of ${text}`).toHaveCount(1)
        const marks = (await row.getByTestId(S.workbench.evidence).locator('mark').allTextContents()).map(canonical)
        expect(marks, 'the quotes marked in the narration').toEqual([...quotes])
        await expect(row.getByTestId(S.workbench.explanation)).toContainText('0.00')
      }
      const rejected = suggestions.and(page.locator('[data-state="rejected"]'))
      await expect(rejected).toHaveCount(1)
      await expect(rejected.getByTestId(S.workbench.rejection)).toContainText('NE-20261115')
      await expect(rejected.getByTestId(S.workbench.rejection)).toContainText('NE-20261118')
      const none = suggestions.and(page.locator('[data-state="none"]'))
      await expect(none).toHaveCount(1)
      await expect(none).toContainText(/no suggestion/i)
      await axeCheck(page, 'workbench-ai')
      await shot(page, 'ai-match-suggestions')

      const groups = await Promise.all(run.lines.slice(1, 3).map((line) => mz.get<MatchGroup>(`/api/match-groups/${str(line, 'aiSuggestion.matchGroupId')}`)))
      expect(groups.map(allocatedItems)).toEqual([[REMIT('NE-20261101')], [REMIT('NE-20261118'), REMIT('NE-20261126')]])
      expect(groups.map((group) => [group.state, group.actorKind, group.proposedBy])).toEqual(groups.map(() => ['PROPOSED', 'AI', analystId]))
      // Segregation of duties: whoever asked for the suggestion cannot take it from the queue.
      const own = await refusal(mz, 'POST', `/api/match-groups/${groups[0].id}/claim`, { ifMatch: present(groups[0].version, 'version') })
      expect([own.status, own.code], 'the requester claiming the AI proposal').toEqual([409, 'segregation_of_duties'])

      const manager = await switchPersona(page, 'finance_manager')
      await page.goto(ROUTES.workbench)
      await page.getByTestId(S.workbench.aiQueue).click()
      const approved: (string | undefined)[] = []
      for (let i = 0; i < groups.length; i += 1) {
        const claimed = await responseOf<MatchGroup>(page, 'POST', '/api/match-groups/claim-next', () => page.getByTestId(S.workbench.claimNext).click())
        expect(claimed.data.actorKind, 'the queue hands out an AI proposal').toBe('AI')
        await approveMatchWithKeyboard(page, mz, claimed.data, manager.user?.id)
        approved.push(claimed.data.id)
      }
      expect(approved.sort(), 'both AI proposals approved').toEqual(groups.map((group) => group.id).sort())
      for (const line of [await november(9), await december(1)]) expect(line.state).toBe('MATCHED')
    })

    await test.step(R3_STEPS[2], async () => {
      await switchPersona(page, 'analyst')
      await page.goto(AI_USAGE)
      const table = page.getByTestId(S.ai.usageTable)
      await expect(table.locator(S.ai.usageRow)).toHaveCount(3)
      const log = await mz.get<Json>('/api/ai/calls')
      const calls = rows(log, 'items')
      expect(calls.map((call) => field(call, 'useCase')).sort()).toEqual(['match-suggest', 'template-draft', 'template-draft'])
      expectAuthoredReplays(calls)
      expect([num(log, 'summary.billedUsdMicros'), num(log, 'summary.replayCalls')], 'billed and replayed').toEqual([0, 3])
      for (const row of await table.locator(S.ai.usageRow).all()) await expect(row).toContainText(/not billed/i)

      await table.locator(S.ai.usageRow).filter({ hasText: /template/i }).first().click()
      const drawer = page.getByTestId(S.ai.drawer)
      await expect(drawer.getByTestId(S.ai.provenance).first()).toContainText(/authored/i)
      await expect(drawer.getByTestId(S.ai.provenance).first()).toContainText(fixtureSetVersion)
      await expect(drawer.locator('[data-rejected="true"]').first(), 'a struck-through validator event').toBeVisible()
      await shot(page, 'ai-trace')
      await page.keyboard.press('Escape')
      await page.getByTestId(S.ai.usageTab).click()
      await expect(page.getByTestId(S.ai.usageSummary)).toBeVisible()
    })

    await test.step('5 (mock stack). The tenant flag switched off makes the AI endpoints answer 409 ai-disabled', async () => {
      const line = await december(2)
      const setTenantSwitch = async (on: boolean) => {
        await switchPersona(page, 'admin')
        await page.goto(AI_USAGE)
        await responseOf(page, 'PUT', '/api/ai/settings', () => page.getByTestId(S.ai.tenantSwitch).click())
        expect((await mz.get<Json>('/api/meta/ai')).tenantEnabled).toBe(on)
      }
      await setTenantSwitch(false)
      await switchPersona(page, 'analyst')
      for (const [path, body] of [
        [`/api/import-files/${hardFileId}/template-draft`, undefined],
        ['/api/bank-lines/suggest-matches', { bankLineIds: [bankLineId(line)] }],
      ] as const) {
        const refused = await refusal(mz, 'POST', path, { body, idempotencyKey: true })
        expect([refused.status, refused.code, field(refused.problem, 'switch')], path).toEqual([409, 'ai-disabled', 'tenant'])
      }
      await page.goto(ROUTES.workbench)
      await page.getByTestId(S.workbench.open).click()
      await expect(page.getByTestId(S.workbench.line(bankLineId(line)))).toBeVisible()
      await expectNoTenantAiControls(page)
      await page.goto(ROUTES.mapper(hardFileId))
      await expect(page.getByTestId('mapper-grid')).toBeVisible()
      await expectNoTenantAiControls(page)
      await page.goto(AI_USAGE)
      await expect(page.getByTestId(S.ai.usageTable), 'the history stays readable').toBeVisible()
      await setTenantSwitch(true)
    })

    await test.step(R3_STEPS[3], async () => {
      // the live gauges need ledger:read, which the admin of the step before does not hold
      await switchPersona(page, 'analyst')
      await page.goto(ROUTES.proof)
      const gaugesReadZero = async () => {
        const gauges = page.locator(S.proof.gauges)
        await expect(gauges.first()).toBeVisible()
        await expect(gauges.and(page.locator('[data-live-violations="0"]')), 'every live gauge reads 0').toHaveCount(await gauges.count())
      }
      await gaugesReadZero()

      const stream = await openSse(page, ['rush'])
      try {
        await responseOf(page, 'POST', '/api/demo/month-end-rush', () => page.getByTestId(S.proof.start).click(), { expectStatus: 202 })
        const finished = () => stream.events.find((event) => event.event === 'rush.completed')
        let worst = 0
        const summary = await eventually(
          async () => {
            worst = Math.max(worst, await invariantViolations(mz))
            return finished()
          },
          (event) => event !== undefined,
          { message: 'the month-end rush to complete', timeout: 6 * 60_000 },
        )
        expect(worst, 'most invariant violations at any poll during the rush').toBe(0)
        const event = sseData(present(summary, 'rush.completed'))
        const figures = field(event, 'summary') ?? event
        expectRush(figures)
      } finally {
        await stream.close()
      }
      await expect(page.getByTestId(S.proof.result)).toBeVisible()
      expect(await invariantViolations(mz), 'invariant violations after the rush').toBe(0)
      await page.reload()
      await gaugesReadZero()

      for (const section of S.proof.sections) await expect(page.getByTestId(section)).toBeVisible()
      await expect(page.getByTestId(S.proof.detectors)).toContainText(/synthetic, held-out/i)
      await expect(page.getByTestId(S.proof.forecast)).toContainText(/simulation/i)
      await expect(page.getByTestId(S.proof.mockExcluded)).toContainText('not billed and are excluded')
      await axeCheck(page, 'proof-complete')
      await shot(page, 'proof-complete')
    })
  })
})

// ---------------------------------------------------------------------------------------------------------------

test.describe('R3 with AI off', { tag: '@off' }, () => {
  test.beforeAll(({ request }) => expectAiMode(request, 'off'))

  test('R3: the same work without AI', { tag: ['@tour', '@r3'] }, async ({ page }) => {
    test.setTimeout(15 * 60_000)
    const mz = api(page)
    let hardFileId!: string
    let analystId: string | undefined

    await test.step(R3_STEPS[4], async () => {
      await page.goto(ROUTES.landing)
      await assertAiOff(page)
      analystId = (await openDemo(page, 'analyst', { scenario: 'going-live' })).user?.id
      expect(await mz.get('/api/meta/ai'), 'signed in').toEqual({ mode: 'off' })
      for (const route of [ROUTES.cockpit, ROUTES.imports, ROUTES.workbench, ROUTES.settings, ROUTES.proof]) {
        await page.goto(route)
        await expect(page.getByTestId(route === ROUTES.proof ? 'proof-page' : SHELL.appShell)).toBeVisible()
        await expectNoAiControls(page)
      }
      await page.goto(AI_USAGE)
      await expect(page.getByTestId('not-found')).toBeVisible()
      await expect(page.getByTestId(S.ai.nav)).toHaveCount(0)

      hardFileId = await openHardFileInMapper(page, mz)
      await expectNoAiControls(page)
      for (const [method, path, body] of [
        ['POST', `/api/import-files/${hardFileId}/template-draft`, undefined],
        ['POST', '/api/bank-lines/suggest-matches', { bankLineIds: [] }],
        ['PUT', '/api/ai/settings', { tenantEnabled: true }],
        ['GET', '/api/ai/calls', undefined],
      ] as const) {
        const answer = await mz.raw(method, path, { body, idempotencyKey: method === 'POST' ? true : undefined })
        expect(answer.status(), `${method} ${path} with AI off`).toBe(404)
      }
    })

    await test.step(R3_STEPS[5], async () => {
      const mapping = await mapNileHardLayout(page, hardFileId)
      expect(mapping.preview?.outcome, `oracle: ${mapping.preview?.oracle?.badge ?? ''}`).toBe('VERIFIED')
      expect(
        { canonicalLinesSha256: field(mapping.preview, 'canonicalLinesSha256'), oracleMethod: mapping.preview?.oracle?.method },
        'the manual template reads what the AI template reads',
      ).toEqual(await heroExpected())
      await activateTemplate(page)
      await waitForHardStatement(mz, hardFileId)
    })

    await test.step(R3_STEPS[6], async () => {
      const november = await uploadBankStatement(page, mz, SAMPLE_FILES.pcbNovember)
      const december = await uploadBankStatement(page, mz, PCB_DECEMBER)
      await page.goto(ROUTES.workbench)
      await page.getByTestId(S.workbench.open).click()

      // November line 9: the candidate finder offers the remittance with the same amount.
      const plain = await november(9)
      expect(plain.state).toBe('UNMATCHED')
      const wanted = REMIT('NE-20261101')
      const found = await mz.get<MatchCandidates>(`/api/bank-lines/${bankLineId(plain)}/candidates`)
      expect(found.candidates?.find((candidate) => candidate.openItemKey === wanted)?.amountDeltaMinor, `the finder offers ${wanted}`).toBe(0)
      await page.getByTestId(S.workbench.line(bankLineId(plain))).click()
      await page.getByTestId(S.workbench.candidate(wanted)).click()
      const manual = await responseOf<MatchGroup>(page, 'POST', '/api/match-groups', () => page.getByTestId(S.workbench.propose).click(), { expectStatus: 201 })

      // December line 1: two solutions balance; the analyst reads the narration and chooses the one it names.
      const ambiguous = await december(1)
      expect(ambiguous.state).toBe('PROPOSED')
      await page.getByTestId(S.workbench.line(bankLineId(ambiguous))).click()
      const solution = page.locator(S.workbench.alternative).filter({ hasText: 'NE-20261118' }).filter({ hasText: 'NE-20261126' })
      const resolved = await responseOf<MatchGroup>(page, 'POST', '/api/match-groups', () => solution.locator(S.workbench.resolve).click(), { expectStatus: 201 })

      const groups = [manual.data, resolved.data]
      expect(groups.map(allocatedItems)).toEqual([[wanted], [REMIT('NE-20261118'), REMIT('NE-20261126')]])
      expect(groups.map((group) => [group.actorKind, group.proposedBy])).toEqual(groups.map(() => ['HUMAN', analystId]))

      const manager = await switchPersona(page, 'finance_manager')
      await page.goto(ROUTES.workbench)
      await page.getByTestId(S.workbench.open).click()
      for (const [line, group] of [[plain, manual.data], [ambiguous, resolved.data]] as const) {
        await page.getByTestId(S.workbench.line(bankLineId(line))).click()
        await approveMatchWithKeyboard(page, mz, group, manager.user?.id)
      }
      expect([(await november(9)).state, (await december(1)).state], 'both matched by hand').toEqual(['MATCHED', 'MATCHED'])
      expect((await december(2)).state, 'the unsolvable deposit stays open').toBe('UNMATCHED')
      await expectNoAiControls(page)
    })
  })
})

// ---------------------------------------------------------------------------------------------------------------

/** The owner's recording session (r3.md 3.5): the clicks of the mock run against a live model, no content assertions. */
test.describe('R3 fixture recording', { tag: '@record' }, () => {
  test('record both AI features', async ({ page }) => {
    test.setTimeout(30 * 60_000)
    const mz = api(page)
    const liveTimeout = 10 * 60_000
    await openDemo(page, 'analyst', { scenario: 'going-live' })
    const fileId = await openHardFileInMapper(page, mz)
    const draft = await draftWithAi(page, mz, fileId, liveTimeout)
    expect(draft.state, 'without a draft, map the file by hand before recording the matches').toBe('DRAFTED')
    await closeOverlays(page)
    await activateTemplate(page)
    await waitForHardStatement(mz, fileId)
    const november = await uploadBankStatement(page, mz, SAMPLE_FILES.pcbNovember)
    const december = await uploadBankStatement(page, mz, PCB_DECEMBER)
    await suggestMatches(page, mz, [await november(7), await november(9), await december(1), await december(2)], liveTimeout)
  })
})

/** r3.md 5.3: quotes compare in canonical form (Latin digits, no bidi marks, no tatweel, single spaces). */
function canonical(text: string): string {
  return words(text.replace(/[٠-٩]/g, (digit) => String(digit.charCodeAt(0) - 0x0660)).replace(/ـ/g, ''))
}
