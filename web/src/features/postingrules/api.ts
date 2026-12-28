import type { components } from '@/api/schema'
import type { QueryParams } from '@/lib/api'
import { apiQuery, pagedQuery } from '@/lib/query'

/** Generated contract types (ledger.md 13). */
export type RulesetSummary = components['schemas']['PostingRulesetSummaryDto']
export type Ruleset = components['schemas']['PostingRulesetDto']
export type RuleSummary = components['schemas']['PostingRuleSummaryDto']
export type RulesetState = NonNullable<RulesetSummary['state']>

export const RULESET_STATES: readonly RulesetState[] = ['ACTIVE', 'SUPERSEDED', 'DRAFT', 'SIMULATED', 'PROPOSED', 'REJECTED']

export const postingRuleKeys = {
  all: ['postingrules'] as const,
  list: (query: QueryParams) => ['postingrules', 'list', query] as const,
  detail: (id: string) => ['postingrules', 'detail', id] as const,
}

/** Every ruleset of the entity (all states, so versions show), ordered purpose, code, version desc by the API. */
export const rulesetsQuery = pagedQuery<RulesetSummary>(postingRuleKeys.list({}), '/api/posting-rulesets', { size: 200 })

export function rulesetQuery(id: string) {
  return apiQuery<Ruleset>(postingRuleKeys.detail(id), `/api/posting-rulesets/${encodeURIComponent(id)}`)
}

/** The ruleset to open first: the requested one, else the ACTIVE STANDARD one, else the first ACTIVE, else the first. */
export function defaultRuleset(rulesets: readonly RulesetSummary[], requested: string | null): RulesetSummary | undefined {
  return (
    (requested ? rulesets.find((ruleset) => ruleset.id === requested) : undefined) ??
    rulesets.find((ruleset) => ruleset.state === 'ACTIVE' && ruleset.purpose === 'STANDARD') ??
    rulesets.find((ruleset) => ruleset.state === 'ACTIVE') ??
    rulesets[0]
  )
}

/** Other versions of the same code, newest first. */
export function versionsOf(rulesets: readonly RulesetSummary[], code: string | undefined): RulesetSummary[] {
  return rulesets.filter((ruleset) => ruleset.code === code).sort((a, b) => (b.versionNo ?? 0) - (a.versionNo ?? 0))
}

// ---------------------------------------------------------------------------------------------------------------
// Ruleset JSON (format 1, ledger.md 12.1), read leniently for display only

export type RuleDefinition = {
  id?: string
  event?: string
  when?: unknown
  description?: string
  lines?: LineTemplate[]
  reverse?: { eventKey?: string; description?: string }
}

export type LineTemplate = {
  forEach?: string
  when?: unknown
  account?: unknown
  amount?: unknown
  key?: unknown
  overflow?: { account?: unknown; key?: unknown }
  party?: unknown
  taxCode?: unknown
  memo?: string
  kind?: string
  aggregate?: boolean
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return !!value && typeof value === 'object' && !Array.isArray(value)
}

/** The rules of a definition (`{rules: [...]}`), keyed by rule id; anything malformed is skipped. */
export function definitionRules(definition: unknown): Map<string, RuleDefinition> {
  const out = new Map<string, RuleDefinition>()
  if (!isRecord(definition) || !Array.isArray(definition.rules)) return out
  for (const rule of definition.rules) {
    if (isRecord(rule) && typeof rule.id === 'string') out.set(rule.id, rule as RuleDefinition)
  }
  return out
}

function valueText(value: unknown): string {
  if (typeof value === 'string') return `"${value}"`
  if (typeof value === 'number' || typeof value === 'boolean') return String(value)
  if (isRecord(value)) {
    if (typeof value.path === 'string') return value.path
    if ('const' in value) return valueText(value.const)
  }
  return JSON.stringify(value)
}

/** `{"systemKey": "SALES"}` -> `S:SALES`; `{"code": "{accountCode}"}` -> `code {accountCode}`; and so on. */
export function accountText(expr: unknown): string {
  if (!isRecord(expr)) return expr === undefined ? '' : JSON.stringify(expr)
  if (typeof expr.systemKey === 'string') return `S:${expr.systemKey}`
  if (typeof expr.code === 'string') return `code ${expr.code}`
  if (typeof expr.id === 'string') return `id ${expr.id}`
  if (expr.keyOf !== undefined) return `keyOf(${keyText(expr.keyOf)})`
  if (typeof expr.systemKeyPath === 'string') return `S:<${expr.systemKeyPath}>`
  return JSON.stringify(expr)
}

/** Amount expressions as a formula: `neg(sum(lines: netMinor))`. */
export function amountText(expr: unknown): string {
  if (typeof expr === 'number') return String(expr)
  if (!isRecord(expr)) return expr === undefined ? '' : JSON.stringify(expr)
  if (typeof expr.path === 'string') return expr.path
  if ('const' in expr) return valueText(expr.const)
  if (expr.neg !== undefined) return `−${wrap(amountText(expr.neg))}`
  if (Array.isArray(expr.add)) return expr.add.map(amountText).join(' + ')
  if (isRecord(expr.sum)) return `sum(${String(expr.sum.over ?? '')}: ${amountText(expr.sum.of)})`
  if (expr.max0 !== undefined) return `max(${amountText(expr.max0)}, 0)`
  if (expr.min0 !== undefined) return `min(${amountText(expr.min0)}, 0)`
  return JSON.stringify(expr)
}

function wrap(text: string): string {
  return /[\s+]/.test(text) ? `(${text})` : text
}

export function keyText(expr: unknown): string {
  if (expr === null || expr === undefined) return ''
  if (typeof expr === 'string') return expr
  if (isRecord(expr) && typeof expr.path === 'string') return `<${expr.path}>`
  return JSON.stringify(expr)
}

const COMPARISONS: Record<string, string> = { gt: '>', lt: '<', ge: '≥', le: '≤', eq: '=', ne: '≠' }

/** Conditions in words-and-symbols: `netMinor > 0 and exists(costMinor)`. */
export function conditionText(cond: unknown): string {
  if (!isRecord(cond)) return cond === undefined ? '' : JSON.stringify(cond)
  for (const [op, symbol] of Object.entries(COMPARISONS)) {
    const args = cond[op]
    if (Array.isArray(args) && args.length === 2) {
      const side = op === 'eq' || op === 'ne' ? valueText : amountText
      return `${side(args[0])} ${symbol} ${side(args[1])}`
    }
  }
  if (typeof cond.exists === 'string') return `exists(${cond.exists})`
  if (Array.isArray(cond.in) && cond.in.length === 2) {
    const options = Array.isArray(cond.in[1]) ? cond.in[1].map(valueText).join(', ') : valueText(cond.in[1])
    return `${valueText(cond.in[0])} in [${options}]`
  }
  if (Array.isArray(cond.and)) return cond.and.map((part) => wrap(conditionText(part))).join(' and ')
  if (Array.isArray(cond.or)) return cond.or.map((part) => wrap(conditionText(part))).join(' or ')
  if (cond.not !== undefined) return `not ${wrap(conditionText(cond.not))}`
  return JSON.stringify(cond)
}

/** r2b P1..P3 (the editor, screen 21 `/app/posting-rules/:id/edit`). */
export type RulesetDetail = components['schemas']['PostingRulesetDetail']
export type CreateRulesetRequest = components['schemas']['CreateRulesetRequest']
export type RulesetTransitionRequest = components['schemas']['RulesetTransitionRequest']

/** One row of `simulationResult.accounts` (the trial-balance diff); read leniently from the JSON. */
export type DiffRow = {
  accountId: string
  accountCode?: string
  nameEn?: string
  liveDebitMinor: number
  liveCreditMinor: number
  simulatedDebitMinor: number
  simulatedCreditMinor: number
  differenceMinor: number
}

export function diffRows(result: unknown): DiffRow[] {
  const accounts = (result as { accounts?: unknown } | null | undefined)?.accounts
  return Array.isArray(accounts) ? (accounts as DiffRow[]) : []
}

export function failedCount(result: unknown): number {
  const failed = (result as { failedEvents?: unknown } | null | undefined)?.failedEvents
  return Array.isArray(failed) ? failed.length : 0
}
