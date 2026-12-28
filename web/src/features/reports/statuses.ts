import { defineStatuses } from '@/components/kit'

/** Money state of a shipment (`v_shipment.money_state`), as chips in the drill-down. */
export const MONEY_STATE = defineStatuses({
  AWAITING_PICKUP: { tone: 'neutral', label: 'reports.moneyState.AWAITING_PICKUP' },
  IN_TRANSIT: { tone: 'progress', label: 'reports.moneyState.IN_TRANSIT' },
  DELIVERED: { tone: 'progress', label: 'reports.moneyState.DELIVERED' },
  PARTIALLY_DELIVERED: { tone: 'caution', label: 'reports.moneyState.PARTIALLY_DELIVERED' },
  OVERDUE: { tone: 'negative', label: 'reports.moneyState.OVERDUE' },
  REMITTED: { tone: 'progress', label: 'reports.moneyState.REMITTED' },
  BANKED: { tone: 'positive', label: 'reports.moneyState.BANKED' },
  RETURNED: { tone: 'neutral', label: 'reports.moneyState.RETURNED' },
  CLOSED: { tone: 'neutral', label: 'reports.moneyState.CLOSED' },
  LOST: { tone: 'negative', label: 'reports.moneyState.LOST' },
  CLAIMED: { tone: 'caution', label: 'reports.moneyState.CLAIMED' },
  RECOVERED: { tone: 'positive', label: 'reports.moneyState.RECOVERED' },
  WRITTEN_OFF: { tone: 'negative', label: 'reports.moneyState.WRITTEN_OFF' },
  EXPIRED: { tone: 'negative', label: 'reports.moneyState.EXPIRED' },
  CANCELLED: { tone: 'neutral', label: 'reports.moneyState.CANCELLED' },
})
