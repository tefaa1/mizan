import { defineStatuses } from '@/components/kit/status'
import type { MoneyState, OrderStatus, ShipmentStatus, StepState } from '@/features/commerce/api'

/** Status vocabularies of the commerce screens; every chip carries the API code as `data-state`. */
export const ORDER_STATUS = defineStatuses<OrderStatus>({
  OPEN: { tone: 'progress', label: 'commerce.orderStatus.OPEN' },
  SHIPPED: { tone: 'progress', label: 'commerce.orderStatus.SHIPPED' },
  DELIVERED: { tone: 'positive', label: 'commerce.orderStatus.DELIVERED' },
  PARTIALLY_DELIVERED: { tone: 'caution', label: 'commerce.orderStatus.PARTIALLY_DELIVERED' },
  RETURNED: { tone: 'neutral', label: 'commerce.orderStatus.RETURNED' },
  LOST: { tone: 'negative', label: 'commerce.orderStatus.LOST' },
  CANCELLED: { tone: 'neutral', label: 'commerce.orderStatus.CANCELLED' },
})

export const SHIPMENT_STATUS = defineStatuses<ShipmentStatus>({
  CREATED: { tone: 'neutral', label: 'commerce.shipmentStatus.CREATED' },
  IN_TRANSIT: { tone: 'progress', label: 'commerce.shipmentStatus.IN_TRANSIT' },
  OUT_FOR_DELIVERY: { tone: 'progress', label: 'commerce.shipmentStatus.OUT_FOR_DELIVERY' },
  DELIVERED: { tone: 'positive', label: 'commerce.shipmentStatus.DELIVERED' },
  PARTIALLY_DELIVERED: { tone: 'caution', label: 'commerce.shipmentStatus.PARTIALLY_DELIVERED' },
  RETURNED: { tone: 'neutral', label: 'commerce.shipmentStatus.RETURNED' },
  LOST: { tone: 'negative', label: 'commerce.shipmentStatus.LOST' },
  CANCELLED: { tone: 'neutral', label: 'commerce.shipmentStatus.CANCELLED' },
})

/** Where the money of a shipment is: the projection SPEC 5.3 names (DELIVERED = cash still at the courier). */
export const MONEY_STATE = defineStatuses<MoneyState>({
  AWAITING_PICKUP: { tone: 'neutral', label: 'commerce.moneyState.AWAITING_PICKUP' },
  IN_TRANSIT: { tone: 'progress', label: 'commerce.moneyState.IN_TRANSIT' },
  DELIVERED: { tone: 'info', label: 'commerce.moneyState.DELIVERED' },
  PARTIALLY_DELIVERED: { tone: 'info', label: 'commerce.moneyState.PARTIALLY_DELIVERED' },
  OVERDUE: { tone: 'negative', label: 'commerce.moneyState.OVERDUE' },
  REMITTED: { tone: 'progress', label: 'commerce.moneyState.REMITTED' },
  BANKED: { tone: 'positive', label: 'commerce.moneyState.BANKED' },
  RETURNED: { tone: 'neutral', label: 'commerce.moneyState.RETURNED' },
  CLOSED: { tone: 'neutral', label: 'commerce.moneyState.CLOSED' },
  LOST: { tone: 'negative', label: 'commerce.moneyState.LOST' },
  CLAIMED: { tone: 'caution', label: 'commerce.moneyState.CLAIMED' },
  RECOVERED: { tone: 'positive', label: 'commerce.moneyState.RECOVERED' },
  WRITTEN_OFF: { tone: 'negative', label: 'commerce.moneyState.WRITTEN_OFF' },
  EXPIRED: { tone: 'negative', label: 'commerce.moneyState.EXPIRED' },
  CANCELLED: { tone: 'neutral', label: 'commerce.moneyState.CANCELLED' },
})

export const STEP_STATE = defineStatuses<StepState>({
  DONE: { tone: 'positive', label: 'commerce.stepState.DONE' },
  CURRENT: { tone: 'progress', label: 'commerce.stepState.CURRENT' },
  PENDING: { tone: 'neutral', label: 'commerce.stepState.PENDING' },
  SKIPPED: { tone: 'neutral', label: 'commerce.stepState.SKIPPED' },
})

export const EVENT_STATUS = defineStatuses({
  NOT_SUBMITTED: { tone: 'neutral', label: 'commerce.eventStatus.NOT_SUBMITTED' },
  PENDING: { tone: 'progress', label: 'commerce.eventStatus.PENDING' },
  POSTED: { tone: 'positive', label: 'commerce.eventStatus.POSTED' },
  FAILED: { tone: 'negative', label: 'commerce.eventStatus.FAILED' },
})
