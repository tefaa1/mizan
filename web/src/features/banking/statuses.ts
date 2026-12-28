import { formatMoney } from '@/lib/money'
import { defineStatuses } from '@/components/kit/status'
import { tOr } from '@/i18n'
import type { BankLineState, BankRuleState, MatchGroupState } from './api'

/** Bank line states (docs/spec/banking.md 4.1). */
export const LINE_STATUS = defineStatuses<BankLineState>({
  UNMATCHED: { tone: 'caution', label: 'banking.lineState.UNMATCHED' },
  PROPOSED: { tone: 'progress', label: 'banking.lineState.PROPOSED' },
  MATCHED: { tone: 'positive', label: 'banking.lineState.MATCHED' },
  RECONCILED: { tone: 'positive', label: 'banking.lineState.RECONCILED' },
  CATEGORIZED: { tone: 'info', label: 'banking.lineState.CATEGORIZED' },
})

/** Match group states (docs/spec/banking.md 4.2). */
export const GROUP_STATUS = defineStatuses<MatchGroupState>({
  PROPOSED: { tone: 'progress', label: 'banking.groupState.PROPOSED' },
  APPROVED: { tone: 'positive', label: 'banking.groupState.APPROVED' },
  REJECTED: { tone: 'negative', label: 'banking.groupState.REJECTED' },
  REVERSED: { tone: 'neutral', label: 'banking.groupState.REVERSED' },
})

/** Bank rule versions (docs/spec/banking.md 4.3). */
export const RULE_STATUS = defineStatuses<BankRuleState>({
  DRAFT: { tone: 'neutral', label: 'banking.ruleState.DRAFT' },
  ACTIVE: { tone: 'positive', label: 'banking.ruleState.ACTIVE' },
  SUPERSEDED: { tone: 'neutral', label: 'banking.ruleState.SUPERSEDED' },
  RETIRED: { tone: 'neutral', label: 'banking.ruleState.RETIRED' },
})

export const ACCOUNT_STATUS = defineStatuses<'ACTIVE' | 'CLOSED'>({
  ACTIVE: { tone: 'positive', label: 'banking.accountState.ACTIVE' },
  CLOSED: { tone: 'neutral', label: 'banking.accountState.CLOSED' },
})

/** Line filters of the workbench: "all" first so matched lines (and their connector lines) stay visible. */
export const LINE_FILTERS = {
  all: [] as BankLineState[],
  open: ['UNMATCHED', 'PROPOSED'] as BankLineState[],
  leftover: [] as BankLineState[],
  UNMATCHED: ['UNMATCHED'] as BankLineState[],
  PROPOSED: ['PROPOSED'] as BankLineState[],
  MATCHED: ['MATCHED', 'RECONCILED'] as BankLineState[],
  CATEGORIZED: ['CATEGORIZED'] as BankLineState[],
} as const

export type LineFilter = keyof typeof LINE_FILTERS
export const LINE_FILTER_KEYS = Object.keys(LINE_FILTERS) as LineFilter[]

export function strategyLabel(strategy: string | undefined): string {
  return strategy ? tOr(`banking.strategy.${strategy}`, strategy) : ''
}

export function categoryLabel(category: string | undefined): string {
  return category ? tOr(`banking.category.${category}`, category) : ''
}

export function actorLabel(actor: string | undefined): string {
  return actor ? tOr(`banking.actor.${actor}`, actor) : ''
}

/** At most this many leftovers in one run (server limit `batch-max`). */
export const SUGGEST_BATCH_MAX = 25

/** A validator's reason in words (docs/spec/r3.md 5.4), with Java's numbers. */
export function aiReasonLabel(reason: string, params: Record<string, unknown> = {}): string {
  const money = (key: string) => (typeof params[key] === 'number' ? formatMoney(params[key], 'EGP') : '')
  const solutions = Array.isArray(params.solutions)
    ? params.solutions.map((solution) => (Array.isArray(solution) ? solution.join(' + ') : String(solution))).join(', ')
    : ''
  return tOr(`banking.ai.reason.${reason}`, reason, {
    difference: money('differenceMinor'),
    tolerance: money('toleranceMinor'),
    solutions,
    ref: typeof params.statementRef === 'string' ? params.statementRef : '',
  })
}
