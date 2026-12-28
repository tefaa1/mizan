import type { components } from '@/api/schema'

/**
 * `/proof/proof.json` (SPEC 8.1), written only by scripts/proof-artifacts.sh (scripts/lib/proof-artifacts.mjs). Not an
 * API DTO: a static file next to the web app. Readers are lenient: any value may be null when its artifact was missing
 * (the object then carries a `missing` note), and additive fields (failed, skipped, source, flaky, dirty) are accepted.
 * Nothing here computes or guesses a number.
 */

export type MissingNote = { missing?: string | null }

export type ProofStamp = MissingNote & {
  generated: boolean
  commit?: string | null
  dirty?: boolean | null
  date?: string | null
  os?: string | null
  cpus?: number | null
  memoryGb?: number | null
  java?: string | null
  node?: string | null
  note?: string | null
  [member: string]: unknown
}

export type ProofInvariantCheck = { id: string; label?: string | null; violations: number | null }

export type ProofInvariants = MissingNote & { source?: string | null; checks: ProofInvariantCheck[] | null }

export type ProofRls = MissingNote & {
  source?: string | null
  readable: Record<string, number | null> | null
  covered: number | null
  exceptions: { relation: string; reason: string }[] | null
  uncovered: string[] | null
}

export type ProofTestCounts = MissingNote & {
  passed: number | null
  total: number | null
  failed?: number | null
  skipped?: number | null
  flaky?: number | null
  source?: string | null
  [member: string]: unknown
}

export type ProofSpike = MissingNote & {
  id: string
  name: string
  target: string
  measured: number | string | boolean | null
  unit?: string | null
  pass: boolean | null
  artifact: string
}

/** The stamp an R3 artifact carries itself; the date is always there (proof-r3.mjs refuses an artifact without one). */
export type ArtifactStamp = {
  commit?: string | null
  date?: string | null
  os?: string | null
  cpuModel?: string | null
  dataset?: string | null
  quiet?: boolean | null
  [member: string]: unknown
}

type Sourced = MissingNote & { source?: string | null; stamp?: ArtifactStamp | null }

export type ProofTourMatrix = Sourced & {
  runs: { tour: string; aiMode: string; passed: number | null; total: number | null; aiCallRows: number | null; aiControls: number | null }[] | null
}

export type ProofBenchmark = MissingNote & {
  id: string
  label: string
  target: string
  unit: string
  measured: number | null
  statistic?: string | null
  samples?: number | null
  dataset?: string | null
  /** False when the target is written for a bigger data set than the one measured: no verdict then. */
  atTargetScale?: boolean
  pass: boolean | null
}

export type ProofBenchmarks = Sourced & { items: ProofBenchmark[] | null }

export type ProofRush = Sourced & { profile?: string | null; summary: Record<string, unknown> | null }

/** k of n with its 95% Wilson bounds (0..1); the unsolvable class may carry a rule-of-three upper bound instead. */
export type Ratio = { k: number; n: number; wilson95?: [number, number] | null; upper?: number | null }

export type ProofDetectors = Sourced & {
  label?: string | null
  generator?: Record<string, unknown> | null
  types: { type: string; recall?: Ratio | null; precision?: Ratio | null }[] | null
  hardClass: { id: string; recall?: Ratio | null }[] | null
}

export type ProofForecast = Sourced & {
  label?: string | null
  scope?: string | null
  backtests: number | null
  horizons: { weeks: string; wapeBp: number | null; biasBp: number | null; coverageBp: number | null; n: number }[] | null
}

export type ProofAiEvals = {
  status: string
  items: (Sourced & {
    useCase: string | null
    split?: string | null
    model: string | null
    answeredModels?: Record<string, number> | null
    effort?: string | null
    promptVersion?: string | null
    metrics?: Record<string, unknown> | null
    gate?: { decision?: string | null } | null
  })[]
  replay?: (Sourced & { cases: number | null; byProvenance: Record<string, number> | null; verdictRegressions: number | null }) | null
}

export type ProofAiSpend = {
  source?: string | null
  liveUsd: number | null
  liveCalls: number | null
  costPerOnboardedLayoutUsd: number | null
  costPerCorrectSuggestionUsd: number | null
}

export type ProofJson = {
  stamp: ProofStamp
  invariants?: ProofInvariants | null
  rls?: ProofRls | null
  tests?: Record<string, ProofTestCounts | null> | null
  spikes?: ProofSpike[] | null
  tourMatrix?: ProofTourMatrix | null
  benchmarks?: ProofBenchmarks | null
  rush?: ProofRush | null
  detectors?: ProofDetectors | null
  forecast?: ProofForecast | null
  aiEvals?: ProofAiEvals | null
  aiSpend?: ProofAiSpend | null
  [member: string]: unknown
}

/** One row of `GET /api/invariants` (ledger.fn_invariant_report for the caller's tenant). */
export type InvariantCheck = components['schemas']['InvariantCheckDto']

export const PROOF_JSON_URL = '/proof/proof.json'

/** Test-id qualifier, the tour's `q()`: "journals_balance" -> "journals-balance". */
export function q(value: string): string {
  return value
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

/** Parses the file leniently; anything that is not an object with a stamp counts as "no artifacts". */
export function readProofJson(value: unknown): ProofJson {
  if (!isRecord(value) || !isRecord(value.stamp)) return { stamp: { generated: false } }
  const stamp = value.stamp as ProofStamp
  return { ...(value as ProofJson), stamp: { ...stamp, generated: stamp.generated === true } }
}

export function isCount(value: unknown): value is number {
  return typeof value === 'number' && Number.isFinite(value)
}

/** A gauge per check id: the seed artifact's count and the live count for the visitor's sandbox, when signed in. */
export type InvariantGauge = {
  id: string
  label: string
  seed: number | null
  /** undefined: no live answer (signed out, or not loaded); null: the live row had no count. */
  live: number | null | undefined
}

export function invariantGauges(artifact: ProofInvariants | null | undefined, live: readonly InvariantCheck[] | undefined): InvariantGauge[] {
  const gauges = new Map<string, InvariantGauge>()
  for (const check of artifact?.checks ?? []) {
    if (!check || typeof check.id !== 'string') continue
    gauges.set(check.id, { id: check.id, label: check.label || check.id, seed: isCount(check.violations) ? check.violations : null, live: undefined })
  }
  for (const row of live ?? []) {
    if (!row || typeof row.check !== 'string') continue
    const current = gauges.get(row.check)
    const liveCount = isCount(row.violations) ? row.violations : null
    if (current) current.live = liveCount
    else gauges.set(row.check, { id: row.check, label: row.description || row.check, seed: null, live: liveCount })
  }
  return [...gauges.values()]
}

/** The count a gauge shows and puts in data-violations: live when the visitor has one, else the artifact's. */
export function gaugeValue(gauge: InvariantGauge): number | null {
  return gauge.live !== undefined ? gauge.live : gauge.seed
}
