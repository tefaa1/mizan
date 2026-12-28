// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import type { MoneyJourney, OrderDetail, Shipment } from '@/features/commerce/api'
import { firstOccurrences, stepLink } from '@/features/commerce/journey-model'
import { OrderPage } from '@/features/commerce/OrderPage'
import { OrdersPage } from '@/features/commerce/OrdersPage'
import { NILE_PARTY, SWIFT_PARTY } from '@/features/intake/fixtures'
import { mockApi, pageOf, renderPage, stubMatchMedia } from '@/features/intake/testing'
import { stubLayout } from '@/test/dom'

let restoreLayout: () => void
let restoreMedia: () => void
beforeAll(() => {
  restoreLayout = stubLayout({ height: 600 })
  restoreMedia = stubMatchMedia()
})
afterAll(() => {
  restoreLayout()
  restoreMedia()
})
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

const ORDER_ID = '0a000000-0000-4000-8000-000000000001'
const SHIPMENT_ID = '0b000000-0000-4000-8000-000000000001'
const DELIVERY_JOURNAL = '0c000000-0000-4000-8000-000000000001'

/** A seeded delivered COD order (SB8196, Nile, delivered 26 Nov, COD 1,250.00, still at the courier). */
const SHIPMENT: Shipment = {
  id: SHIPMENT_ID,
  orderId: ORDER_ID,
  orderNumber: 'SB8196',
  awb: 'NE26112601',
  kind: 'FORWARD',
  status: 'DELIVERED',
  moneyState: 'DELIVERED',
  currency: 'EGP',
  providerCode: 'NILE',
  providerPartyId: NILE_PARTY.id,
  expectedCodMinor: 125_000,
  finalCodMinor: 125_000,
  codDueMinor: 125_000,
  pickedUpOn: '2026-11-24',
  deliveredOn: '2026-11-26',
  referenceOnly: false,
}

const ORDER: OrderDetail = {
  id: ORDER_ID,
  entityId: '00000000-0000-0000-0004-000000000001',
  orderNumber: 'SB8196',
  externalId: '5100000008196',
  channel: 'shopify',
  source: 'SHOPIFY_MOCK',
  currency: 'EGP',
  paymentMethod: 'COD',
  status: 'DELIVERED',
  orderedAt: '2026-11-23T10:00:00Z',
  orderedOn: '2026-11-23',
  customerLabel: 'م. أحمد (fictional)',
  city: 'Nasr City',
  governorate: 'Cairo',
  subtotalMinor: 115_000,
  shippingGrossMinor: 10_000,
  totalMinor: 125_000,
  tags: [],
  lines: [{ id: '0d000000-0000-4000-8000-000000000001', lineNo: 1, sku: 'SB-ROSE-50', title: 'زيت الورد 50 مل', taxCode: 'EG-VAT-14', qty: 1, deliveredQty: 1, unitPriceMinor: 115_000, netMinor: 100_877 }],
  shipments: [SHIPMENT],
}

const JOURNEY: MoneyJourney = {
  shipment: SHIPMENT,
  order: { id: ORDER_ID, orderNumber: 'SB8196', orderedOn: '2026-11-23', paymentMethod: 'COD', currency: 'EGP', totalMinor: 125_000 },
  openItemKey: 'SHIPMENT:NE26112601',
  initialCodMinor: 125_000,
  lines: [],
  codChanges: [],
  timeline: [{ status: 'DELIVERED', occurredAt: '2026-11-26T12:00:00Z', applied: true }],
  businessEvent: { eventKey: `OrderDelivered:${SHIPMENT_ID}`, eventType: 'OrderDelivered', status: 'POSTED', journalId: DELIVERY_JOURNAL, journalNumber: 'JV-2026-11-00412' },
  journals: [{ id: DELIVERY_JOURNAL, number: 'JV-2026-11-00412', documentDate: '2026-11-26', sourceModule: 'commerce', sourceType: 'OrderDelivered', itemAmountMinor: 125_000, reversed: false, late: false }],
  openItems: [{ itemKey: 'SHIPMENT:NE26112601', accountCode: '1150', currency: 'EGP', side: 'DEBIT', openedOn: '2026-11-26', originalMinor: 125_000, balanceMinor: 125_000 }],
  settlements: [],
  exceptions: [],
  hops: [],
  steps: [
    { stage: 'ORDERED', state: 'DONE', on: '2026-11-23', amountMinor: 125_000 },
    { stage: 'PICKED_UP', state: 'DONE', on: '2026-11-24' },
    { stage: 'OUT_FOR_DELIVERY', state: 'DONE', on: '2026-11-26' },
    { stage: 'DELIVERED', state: 'DONE', on: '2026-11-26', amountMinor: 125_000 },
    { stage: 'POSTED', state: 'DONE', on: '2026-11-26', reference: 'JV-2026-11-00412' },
    { stage: 'REMITTED', state: 'PENDING' },
    { stage: 'BANKED', state: 'PENDING' },
  ],
}

describe('orders and shipments (screen 5)', () => {
  it('lists shipments with their money state and filters them on the server', async () => {
    const calls = mockApi({
      'GET /api/parties': () => pageOf([SWIFT_PARTY, NILE_PARTY]),
      'GET /api/shipments': () => ({ items: [SHIPMENT], nextCursor: 'abc' }),
    })
    const view = renderPage(<OrdersPage />, { path: '/app/orders' })
    const row = await screen.findByTestId(`orders-shipment-${SHIPMENT_ID}`)
    expect(row.textContent).toContain('NE26112601')
    expect(within(row).getByTestId(`orders-money-state-${SHIPMENT_ID}`).getAttribute('data-state')).toBe('DELIVERED')
    expect(row.querySelector('[data-minor="125000"]')?.getAttribute('data-currency')).toBe('EGP')
    expect(screen.getByText('Load more')).toBeTruthy()

    fireEvent.change(screen.getByTestId('orders-filter-money-state'), { target: { value: 'OVERDUE' } })
    fireEvent.change(screen.getByTestId('orders-filter-reference'), { target: { value: 'only' } })
    await waitFor(() => {
      const last = calls.filter((call) => call.path === '/api/shipments').at(-1)!
      expect(last.query.get('moneyState')).toBe('OVERDUE')
      expect(last.query.get('referenceOnly')).toBe('true')
    })

    fireEvent.keyDown(await screen.findByTestId(`orders-shipment-${SHIPMENT_ID}`), { key: 'Enter' })
    await waitFor(() => expect(view.router.state.location.pathname).toBe(`/app/orders/${ORDER_ID}`))
  })
})

describe('order money journey (screen 6)', () => {
  it('shows the delivery journal and the open cash-at-courier item', async () => {
    mockApi({
      [`GET /api/orders/${ORDER_ID}`]: () => ORDER,
      [`GET /api/shipments/${SHIPMENT_ID}/money-journey`]: () => JOURNEY,
      [`GET /api/journals/${DELIVERY_JOURNAL}`]: () => ({ id: DELIVERY_JOURNAL, number: 'JV-2026-11-00412', lines: [{ id: 'l1', lineNo: 1, accountCode: '1150', accountNameEn: 'Cash at courier', debitMinor: 125_000, openItemKey: 'SHIPMENT:NE26112601', functionalCurrency: 'EGP' }] }),
    })
    renderPage(<OrderPage />, { path: `/app/orders/${ORDER_ID}`, pattern: '/app/orders/:id' })
    const panel = await screen.findByTestId('order-money-journey')
    const journal = await within(panel).findByTestId(`order-journal-${DELIVERY_JOURNAL}`)
    expect(journal.textContent).toContain('JV-2026-11-00412')
    const item = within(panel).getByTestId('order-open-item-shipment-ne26112601')
    expect(item.getAttribute('data-minor')).toBe('125000')
    expect(item.getAttribute('data-currency')).toBe('EGP')

    const posted = within(panel).getByTestId('order-step-ne26112601-posted')
    expect(posted.getAttribute('data-state')).toBe('DONE')
    expect(within(posted).getByRole('link').getAttribute('href')).toBe(`/app/journals/${DELIVERY_JOURNAL}`)
    expect(within(panel).getByTestId('order-step-ne26112601-remitted').getAttribute('data-state')).toBe('PENDING')

    fireEvent.click(within(journal).getByRole('button', { name: 'Show postings' }))
    const postings = await screen.findByTestId(`order-postings-${DELIVERY_JOURNAL}`)
    expect(postings.textContent).toContain('Cash at courier')
    expect(document.querySelector('[data-ai-control]')).toBeNull()
  })
})

describe('journey model', () => {
  it('gives each journal and open item one test id on the page, and links steps to their sources', () => {
    const second: MoneyJourney = { ...JOURNEY, shipment: { ...SHIPMENT, id: 'other', awb: 'NE2' } }
    const firsts = firstOccurrences([JOURNEY, second])
    expect(firsts.journals.get(DELIVERY_JOURNAL)).toBe(SHIPMENT_ID)
    expect(firsts.items.get('SHIPMENT:NE26112601')).toBe(SHIPMENT_ID)
    expect(stepLink({ stage: 'REMITTED', state: 'DONE' }, { ...JOURNEY, settlements: [{ settlementLineId: 's', statementId: 'st1', status: 'POSTED', exceptionTypes: [] }] })).toBe('/app/statements/st1')
    expect(stepLink({ stage: 'CLAIMED', state: 'DONE' }, { ...JOURNEY, exceptions: [{ id: 'e', state: 'IN_CLAIM', type: 'DELIVERED_NOT_REMITTED', triggerDate: '2026-11-30', claimId: 'c1' }] })).toBe('/app/claims/c1')
  })
})
