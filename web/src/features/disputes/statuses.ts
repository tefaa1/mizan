import { defineStatuses } from '@/components/kit/status'
import { t, tOr } from '@/i18n'
import type { ClaimState, ExceptionState, ExceptionType, LineDecision, RecoveryKind, RecoveryState } from './api'

/** Exception states (docs/spec/disputes.md 6): open work needs attention, terminal states are quiet. */
export const EXCEPTION_STATUS = defineStatuses<ExceptionState>({
  OPEN: { tone: 'caution', label: 'disputes.exceptionState.OPEN' },
  IN_CLAIM: { tone: 'progress', label: 'disputes.exceptionState.IN_CLAIM' },
  ACCEPTED: { tone: 'positive', label: 'disputes.exceptionState.ACCEPTED' },
  REJECTED: { tone: 'negative', label: 'disputes.exceptionState.REJECTED' },
  PARTIAL: { tone: 'caution', label: 'disputes.exceptionState.PARTIAL' },
  RECOVERED: { tone: 'positive', label: 'disputes.exceptionState.RECOVERED' },
  WRITE_OFF_REQUESTED: { tone: 'progress', label: 'disputes.exceptionState.WRITE_OFF_REQUESTED' },
  WRITTEN_OFF: { tone: 'neutral', label: 'disputes.exceptionState.WRITTEN_OFF' },
  EXPIRED: { tone: 'negative', label: 'disputes.exceptionState.EXPIRED' },
  DISMISSED: { tone: 'neutral', label: 'disputes.exceptionState.DISMISSED' },
})

export const CLAIM_STATUS = defineStatuses<ClaimState>({
  DRAFT: { tone: 'neutral', label: 'disputes.claimState.DRAFT' },
  SUBMITTED: { tone: 'progress', label: 'disputes.claimState.SUBMITTED' },
  ACKNOWLEDGED: { tone: 'progress', label: 'disputes.claimState.ACKNOWLEDGED' },
  RESPONDED: { tone: 'info', label: 'disputes.claimState.RESPONDED' },
  NEGOTIATING: { tone: 'caution', label: 'disputes.claimState.NEGOTIATING' },
  ESCALATED: { tone: 'caution', label: 'disputes.claimState.ESCALATED' },
  SETTLED: { tone: 'positive', label: 'disputes.claimState.SETTLED' },
  CLOSED: { tone: 'neutral', label: 'disputes.claimState.CLOSED' },
  WITHDRAWN: { tone: 'neutral', label: 'disputes.claimState.WITHDRAWN' },
})

/** A line's decision from the courier's response; NONE until the response is imported or recorded. */
export const DECISION_STATUS = defineStatuses<LineDecision | 'NONE'>({
  NONE: { tone: 'neutral', label: 'disputes.decision.NONE' },
  ACCEPTED: { tone: 'positive', label: 'disputes.decision.ACCEPTED' },
  REJECTED: { tone: 'negative', label: 'disputes.decision.REJECTED' },
  PARTIAL: { tone: 'caution', label: 'disputes.decision.PARTIAL' },
})

export const RECOVERY_STATUS = defineStatuses<RecoveryState>({
  PENDING_APPROVAL: { tone: 'progress', label: 'disputes.recoveryState.PENDING_APPROVAL' },
  ALLOCATED: { tone: 'positive', label: 'disputes.recoveryState.ALLOCATED' },
  REJECTED: { tone: 'negative', label: 'disputes.recoveryState.REJECTED' },
})

export const EXCEPTION_TYPES: readonly ExceptionType[] = [
  'DELIVERED_NOT_REMITTED',
  'SHORT_COLLECTION',
  'SHORT_REMITTANCE',
  'FEE_OVERCHARGE',
  'DUPLICATE_CHARGE',
  'WEIGHT_BAND_DISPUTE',
  'FEE_INVOICE_MISMATCH',
  'GATEWAY_FEE_MISMATCH',
  'LOST_PARCEL',
  'STATUS_CONFLICT',
  'UNKNOWN_SHIPMENT',
  'CHARGEBACK',
  'STATEMENT_DOES_NOT_FOOT',
  'STATEMENT_GAP',
]

/** Type tabs on the exceptions screen: families of exception types, as the finance team talks about them. */
export const TYPE_GROUPS = {
  all: [],
  cash: ['DELIVERED_NOT_REMITTED', 'SHORT_COLLECTION', 'SHORT_REMITTANCE'],
  fees: ['FEE_OVERCHARGE', 'DUPLICATE_CHARGE', 'WEIGHT_BAND_DISPUTE', 'FEE_INVOICE_MISMATCH', 'GATEWAY_FEE_MISMATCH'],
  parcels: ['LOST_PARCEL', 'STATUS_CONFLICT', 'UNKNOWN_SHIPMENT', 'CHARGEBACK'],
  statements: ['STATEMENT_DOES_NOT_FOOT', 'STATEMENT_GAP'],
} as const satisfies Record<string, readonly ExceptionType[]>

export type TypeGroup = keyof typeof TYPE_GROUPS
export const TYPE_GROUP_KEYS = Object.keys(TYPE_GROUPS) as TypeGroup[]

/**
 * State views on the exceptions screen. "Open work" is the default: everything not terminal, so a new claim's
 * candidates (OPEN) and the write-offs waiting for approval (WRITE_OFF_REQUESTED) are both in front of the user.
 * "Expiring" is the server's expiring queue (OPEN and IN_CLAIM due within 5 business days).
 */
export const STATE_VIEWS = {
  open: ['OPEN', 'IN_CLAIM', 'ACCEPTED', 'REJECTED', 'PARTIAL', 'EXPIRED', 'WRITE_OFF_REQUESTED'],
  expiring: [],
  claimed: ['IN_CLAIM', 'ACCEPTED', 'REJECTED', 'PARTIAL'],
  writeOff: ['EXPIRED', 'WRITE_OFF_REQUESTED', 'WRITTEN_OFF'],
  closed: ['RECOVERED', 'WRITTEN_OFF', 'DISMISSED'],
  all: [],
} as const satisfies Record<string, readonly ExceptionState[]>

export type StateView = keyof typeof STATE_VIEWS
export const STATE_VIEW_KEYS = Object.keys(STATE_VIEWS) as StateView[]

/** The expiring queue's horizon (PRODUCT 10.4, SPEC 5.7). */
export const EXPIRING_WITHIN_BUSINESS_DAYS = 5

/** Exception states from which a write-off can be requested (docs/spec/disputes.md 6). */
export const WRITE_OFF_FROM: readonly ExceptionState[] = ['ACCEPTED', 'PARTIAL', 'REJECTED', 'EXPIRED']

export function exceptionTypeLabel(type: string | undefined): string {
  return type ? labelOr(`disputes.type.${type}`, type) : ''
}

export function exceptionTypeLabelAr(type: string | undefined): string {
  return type ? labelOr(`disputes.typeAr.${type}`, type) : ''
}

export const RECOVERY_KINDS: readonly RecoveryKind[] = ['CREDIT_NOTE', 'STATEMENT_ADJUSTMENT', 'BANK_TRANSFER', 'LUMP_SUM']

/** Kinds a claim in `state` accepts (docs/spec/disputes.md 9.7): decided lines first, a lump sum from submission on. */
export function recoveryKindsFor(state: ClaimState | undefined): RecoveryKind[] {
  if (state === 'RESPONDED' || state === 'NEGOTIATING') return [...RECOVERY_KINDS]
  if (state === 'SUBMITTED' || state === 'ACKNOWLEDGED' || state === 'ESCALATED') return ['LUMP_SUM']
  return []
}

/** The claim's happy path, shown as a stepper; side states (negotiating, escalated, withdrawn) are called out. */
export const CLAIM_STEPS = ['DRAFT', 'SUBMITTED', 'ACKNOWLEDGED', 'RESPONDED', 'SETTLED', 'CLOSED'] as const satisfies readonly ClaimState[]

/** Where a side state sits on the stepper: negotiating and escalated wait for (more of) the response. */
export function stepIndexOf(state: ClaimState | undefined): number {
  switch (state) {
    case 'NEGOTIATING':
      return CLAIM_STEPS.indexOf('RESPONDED')
    case 'ESCALATED':
      return CLAIM_STEPS.indexOf('ACKNOWLEDGED')
    case undefined:
    case 'WITHDRAWN':
      return -1
    default:
      return CLAIM_STEPS.indexOf(state)
  }
}

/** A runtime key's message, else the code in words ("FEE_OVERCHARGE" -> "Fee overcharge"). */
function labelOr(key: string, code: string): string {
  return tOr(key, code.replace(/_/g, ' ').toLowerCase().replace(/^./, (first) => first.toUpperCase()))
}

/** The contract's liability rule in words (FULL_EXPOSURE, DECLARED_VALUE_CAPPED, ...); unknown rules show as sent. */
export function liabilityRuleLabel(rule: string | undefined): string {
  switch (rule) {
    case undefined:
      return ''
    case 'FULL_EXPOSURE':
      return t('disputes.liability.FULL_EXPOSURE')
    case 'DECLARED_VALUE_CAPPED':
      return t('disputes.liability.DECLARED_VALUE_CAPPED')
    case 'FLAT_CAP_BY_WEIGHT':
      return t('disputes.liability.FLAT_CAP_BY_WEIGHT')
    case 'VALUE_PLUS_SHIPPING':
      return t('disputes.liability.VALUE_PLUS_SHIPPING')
    default:
      return rule
  }
}

/** The same rule in Arabic, for the evidence pack. */
export function liabilityRuleLabelAr(rule: string | undefined): string {
  return rule ? tOr(`disputes.liabilityAr.${rule}`, rule) : ''
}
