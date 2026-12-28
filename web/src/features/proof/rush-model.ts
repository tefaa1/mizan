/**
 * The month-end rush as the page sees it (r3.md 9.3, 9.4): the SSE topic `rush` sends `rush.snapshot` on subscribe, then
 * `rush.progress`, then `rush.completed` with the summary. The bench artifact holds the same summary.
 */

export type RushState = 'NONE' | 'RUNNING' | 'COMPLETED' | 'FAILED'

export type RushProgress = {
  phase: string | null
  submitted: number | null
  processed: number | null
  postings: number | null
  numberingLagSeconds: number | null
  chainerLagSeconds: number | null
  invariantViolations: number | null
}

export type RushSummary = {
  durationSeconds: number | null
  postings: number | null
  postingsPerSecond: number | null
  numberingLagMaxSeconds: number | null
  chainerLagMaxSeconds: number | null
  invariantViolationsMax: number | null
  /** Webhooks, jobs and business events that failed for good; null when the run did not count all three. */
  failedWork: number | null
  pass: boolean | null
}

export type RushView = { state: RushState; progress: RushProgress | null; summary: RushSummary | null }

export const NO_RUSH: RushView = { state: 'NONE', progress: null, summary: null }

function record(value: unknown): Record<string, unknown> | null {
  return typeof value === 'object' && value !== null && !Array.isArray(value) ? (value as Record<string, unknown>) : null
}

function numberOf(source: Record<string, unknown>, ...names: string[]): number | null {
  for (const name of names) {
    const value = source[name]
    if (typeof value === 'number' && Number.isFinite(value)) return value
  }
  return null
}

/** Accepts the summary itself or an event that carries it, with r3.md 8.2's short names or 9.4's `Seconds` names. */
export function readRushSummary(value: unknown): RushSummary | null {
  const outer = record(value)
  const source = record(outer?.summary) ?? outer
  if (!source) return null
  const failed = [numberOf(source, 'failedWebhooks'), numberOf(source, 'deadJobs'), numberOf(source, 'failedEvents')]
  const summary: RushSummary = {
    durationSeconds: numberOf(source, 'durationSeconds', 'durationS'),
    postings: numberOf(source, 'postings'),
    postingsPerSecond: numberOf(source, 'postingsPerSecond', 'postingsPerS'),
    numberingLagMaxSeconds: numberOf(source, 'numberingLagMaxSeconds', 'numberingLagMaxS'),
    chainerLagMaxSeconds: numberOf(source, 'chainerLagMaxSeconds', 'chainerLagMaxS'),
    invariantViolationsMax: numberOf(source, 'invariantViolationsMax', 'maxInvariantViolations'),
    failedWork: failed.includes(null) ? null : failed.reduce<number>((sum, count) => sum + (count ?? 0), 0),
    // a run that did not count its failed work cannot have passed
    pass: typeof source.pass === 'boolean' && !failed.includes(null) ? source.pass : null,
  }
  return Object.values(summary).every((member) => member === null) ? null : summary
}

export function readRushProgress(value: unknown): RushProgress | null {
  const source = record(value)
  if (!source) return null
  return {
    phase: typeof source.phase === 'string' ? source.phase : null,
    submitted: numberOf(source, 'submitted'),
    processed: numberOf(source, 'processed'),
    postings: numberOf(source, 'postings'),
    numberingLagSeconds: numberOf(source, 'numberingLagSeconds'),
    chainerLagSeconds: numberOf(source, 'chainerLagSeconds'),
    invariantViolations: numberOf(source, 'invariantViolations'),
  }
}

export function readRushSnapshot(value: unknown): RushView {
  const source = record(value)
  const state = source?.state
  if (state !== 'RUNNING' && state !== 'COMPLETED' && state !== 'FAILED') return NO_RUSH
  return { state, progress: null, summary: readRushSummary(source?.summary) }
}
