import { Clock3, KeyRound, Lock } from 'lucide-react'
import { defineStatuses } from '@/components/kit/status'

export const JOURNAL_KIND_STATUS = defineStatuses({
  RULE: { tone: 'neutral', label: 'ledger.kind.RULE' },
  REVERSAL: { tone: 'caution', label: 'ledger.kind.REVERSAL' },
  ADJUSTMENT: { tone: 'info', label: 'ledger.kind.ADJUSTMENT' },
})

export const NUMBERING_STATUS = defineStatuses({
  NUMBERED: { tone: 'positive', label: 'ledger.journal.numbering.NUMBERED' },
  PENDING: { tone: 'progress', label: 'ledger.journal.numbering.PENDING' },
})

export const BALANCE_STATUS = defineStatuses({
  BALANCED: { tone: 'positive', label: 'ledger.trialBalance.balanced' },
  UNBALANCED: { tone: 'negative', label: 'ledger.trialBalance.unbalanced' },
})

/** Icons of the non-status badges (neutral chips told apart by icon and word). */
export const BADGE_ICONS = { control: Lock, late: Clock3, systemKey: KeyRound } as const
