import type { StatusTone } from '@/components/kit/status'

const DONE = new Set(['ACTIVE', 'APPROVED', 'ACCEPTED', 'CLEARED', 'COMPLETED', 'CONFIRMED', 'EXECUTED', 'FILED', 'PAID', 'POSTED', 'RELEASED', 'SETTLED', 'VERIFIED'])
const STOPPED = new Set(['BLOCKED', 'FAILED', 'REJECTED', 'RETURNED'])
const MOVING = new Set(['EXPORTED', 'PROCESSING', 'SCHEDULED', 'SENT', 'SUBMITTED'])

/** The tone a state code usually means; anything unknown stays neutral rather than guessing good or bad. */
export function stateTone(state: string | null | undefined): StatusTone {
  if (!state) return 'neutral'
  if (DONE.has(state)) return 'positive'
  if (STOPPED.has(state)) return 'negative'
  if (MOVING.has(state) || /^(PENDING|IN)_|^PENDING$|_PENDING$/.test(state)) return 'progress'
  return 'neutral'
}
