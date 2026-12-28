import { defineConfig, devices, type ReporterDescription } from '@playwright/test'
import { BASE_URL } from './support/env'

// `playwright test --list` runs the reporters too: keep it from replacing the last real run's HTML report and the
// JSON report that scripts/proof-artifacts.sh reads (a listing reports every test as skipped).
// The gate's second run (AI in mock mode) keeps its reports beside the first run's instead of replacing them.
const mockStack = process.env.MIZAN_AI_STACK === 'mock'
const listing = process.argv.includes('--list')
const reporter: ReporterDescription[] = listing
  ? [['list']]
  : [
      ['list'],
      // On GitHub Actions a failure also becomes an annotation, readable on the run page without opening the log.
      ...(process.env.GITHUB_ACTIONS ? ([['github']] satisfies ReporterDescription[]) : []),
      ['html', { open: 'never', outputFolder: mockStack ? 'playwright-report/mock' : 'playwright-report' }],
      ['json', { outputFile: `artifacts/playwright-report${mockStack ? '-mock' : ''}.json` }],
    ]

/**
 * End-to-end tests against the compose stack (scripts/demo-gate.sh brings it up from a clean state).
 *
 * - tests/: platform and skeleton specs; tours/: the release acceptance tours (PRODUCT 11).
 * - Projects: `edge` drives the locally installed Microsoft Edge (no browser download); `chromium` is the CI browser.
 * - One worker: every test claims its own sandbox, and sandbox creation is rate-limited per client IP (10 per hour).
 * - Retries: one, so a failure leaves a trace (`on-first-retry`); a test that only passes on the retry still fails the
 *   run (`failOnFlakyTests`), so the gate never hides a flaky step.
 * - AI modes (r3.md 10): a stack runs with AI off or in mock mode, and the run selects the tests that belong to it:
 *   `--grep-invert "@mock|@record"` for off, `--grep @mock` for mock. `@record` is the owner's (scripts/ai-record.sh).
 * - Reports: list on the console, HTML in playwright-report/, and JSON in artifacts/playwright-report.json, which
 *   scripts/proof-artifacts.sh turns into the Proof page's test counts.
 */
export default defineConfig({
  testDir: '.',
  testMatch: ['tests/**/*.spec.ts', 'tours/**/*.spec.ts'],
  testIgnore: ['**/node_modules/**'],
  outputDir: mockStack ? 'test-results/mock' : 'test-results',
  // Specs get two minutes; a tour raises its own budget with test.setTimeout.
  timeout: 120_000,
  // Generous: many screens update from SSE pushes after background jobs (file pipeline, matching, posting).
  expect: { timeout: 30_000 },
  fullyParallel: false,
  workers: 1,
  retries: 1,
  failOnFlakyTests: true,
  forbidOnly: !!process.env.CI,
  reporter,
  use: {
    baseURL: BASE_URL,
    trace: 'on-first-retry',
    screenshot: 'only-on-failure',
    actionTimeout: 15_000,
    navigationTimeout: 30_000,
    locale: 'en-GB',
    timezoneId: 'Africa/Cairo',
  },
  projects: [
    // Video is off locally because it needs a separate ffmpeg download; traces still record.
    {
      name: 'edge',
      use: { ...devices['Desktop Edge'], channel: 'msedge', viewport: { width: 1440, height: 900 }, video: 'off' },
    },
    {
      name: 'chromium',
      use: { ...devices['Desktop Chrome'], viewport: { width: 1440, height: 900 }, video: 'on-first-retry' },
    },
  ],
})
