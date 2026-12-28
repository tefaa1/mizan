import type { components } from '@/api/schema'
import { apiGet, type QueryParams } from '@/lib/api'
import { apiQuery, cursorQuery } from '@/lib/query'

/**
 * Commerce API (docs/spec/commerce.md section 11, all GET). Payload types come from the generated OpenAPI types;
 * this file names them and builds the TanStack Query options.
 */
type Schemas = components['schemas']

export type OrderSummary = Schemas['OrderSummary']
export type OrderDetail = Schemas['OrderDetail']
export type OrderLine = Schemas['OrderLineDto']
export type Shipment = Schemas['ShipmentSummary']
export type MoneyJourney = Schemas['MoneyJourney']
export type JourneyStep = Schemas['JourneyStep']
export type JournalRef = Schemas['JournalRef']
export type OpenItemRef = Schemas['OpenItemRef']
export type SettlementRef = Schemas['SettlementRef']
export type ExceptionRef = Schemas['ExceptionRef']
export type CodChange = Schemas['CodChangeDto']
export type StatusEvent = Schemas['StatusEventDto']
export type Journal = Schemas['JournalDto']

export type OrderStatus = NonNullable<OrderSummary['status']>
export type ShipmentStatus = NonNullable<Shipment['status']>
export type MoneyState = NonNullable<Shipment['moneyState']>
export type ShipmentKind = NonNullable<Shipment['kind']>
export type JourneyStage = NonNullable<JourneyStep['stage']>
export type StepState = NonNullable<JourneyStep['state']>

export const ORDER_STATUSES: readonly OrderStatus[] = ['OPEN', 'SHIPPED', 'DELIVERED', 'PARTIALLY_DELIVERED', 'RETURNED', 'LOST', 'CANCELLED']
export const SHIPMENT_STATUSES: readonly ShipmentStatus[] = ['CREATED', 'IN_TRANSIT', 'OUT_FOR_DELIVERY', 'DELIVERED', 'PARTIALLY_DELIVERED', 'RETURNED', 'LOST', 'CANCELLED']
export const MONEY_STATES: readonly MoneyState[] = [
  'AWAITING_PICKUP',
  'IN_TRANSIT',
  'DELIVERED',
  'PARTIALLY_DELIVERED',
  'OVERDUE',
  'REMITTED',
  'BANKED',
  'RETURNED',
  'CLOSED',
  'LOST',
  'CLAIMED',
  'RECOVERED',
  'WRITTEN_OFF',
  'EXPIRED',
  'CANCELLED',
]
export const SHIPMENT_KINDS: readonly ShipmentKind[] = ['FORWARD', 'EXCHANGE', 'RETURN_PICKUP', 'CASH_COLLECTION']

export const commerceKeys = {
  all: ['commerce'] as const,
  orders: (query: QueryParams) => ['commerce', 'orders', query] as const,
  order: (id: string) => ['commerce', 'order', id] as const,
  shipments: (query: QueryParams) => ['commerce', 'shipments', query] as const,
  journey: (shipmentId: string) => ['commerce', 'journey', shipmentId] as const,
  journal: (journalId: string) => ['commerce', 'journal', journalId] as const,
}

/** GET /api/orders: newest first, keyset cursor, 100 a page. */
export function ordersQuery(query: QueryParams) {
  return cursorQuery<OrderSummary>(commerceKeys.orders(query), '/api/orders', { query: { ...query, limit: 100 } })
}

/** GET /api/shipments: keyset cursor, 100 a page. */
export function shipmentsQuery(query: QueryParams) {
  return cursorQuery<Shipment>(commerceKeys.shipments(query), '/api/shipments', { query: { ...query, limit: 100 } })
}

/** GET /api/orders/{id}: the order with its lines and shipments. */
export function orderQuery(id: string) {
  return apiQuery<OrderDetail>(commerceKeys.order(id), `/api/orders/${id}`)
}

/** GET /api/shipments/{id}/money-journey: one shipment from order to bank, with its journals and open items. */
export function journeyQuery(shipmentId: string) {
  return apiQuery<MoneyJourney>(commerceKeys.journey(shipmentId), `/api/shipments/${shipmentId}/money-journey`)
}

/** GET /api/journals/{id} (ledger): the postings of a journal, loaded when a journal is expanded in the journey. */
export function journalQuery(journalId: string) {
  return {
    queryKey: commerceKeys.journal(journalId),
    queryFn: ({ signal }: { signal: AbortSignal }) => apiGet<Journal>(`/api/journals/${journalId}`, { signal }),
    staleTime: 60_000,
  }
}
