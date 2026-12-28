// @vitest-environment jsdom
import { cleanup, screen, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { mockApi, renderPage, stubMatchMedia } from '@/features/banking/testing'
import { contributionBars, cubeRows, keyLabel, marginPercent, marginQueryParams, measureOf, orderComponents, orderLines, rowTestId, toCubeRow } from './model'
import { landedRows } from './landed'
import { MarginTable, ProfitabilityPage } from './ProfitabilityPage'

const NILE = { id: '00000000-0000-0000-0000-00000000d001', code: 'NILE' }

const REPORT = {
  currency: 'EGP',
  from: '2026-09-01',
  to: '2026-12-02',
  groupBy: 'provider,paymentMethod',
  dims: ['provider', 'paymentMethod'],
  mode: 'ROLLUP',
  rows: [
    { keys: { provider: NILE, paymentMethod: 'COD' }, grouping: { provider: false, paymentMethod: false }, orders: 2, revenueMinor: 150_000, contributionMinor: 40_000, marginBp: 2667, estimatedMinor: 4_000 },
    { keys: { provider: NILE, paymentMethod: 'CARD' }, grouping: { provider: false, paymentMethod: false }, orders: 1, revenueMinor: 136_800, contributionMinor: 30_000, marginBp: 2193, estimatedMinor: 0 },
    { keys: { provider: NILE, paymentMethod: null }, grouping: { provider: false, paymentMethod: true }, orders: 3, revenueMinor: 286_800, contributionMinor: 70_000, marginBp: 2441, estimatedMinor: 4_000 },
    { keys: { provider: null, paymentMethod: null }, grouping: { provider: true, paymentMethod: true }, orders: 3, revenueMinor: 286_800, contributionMinor: 70_000, marginBp: 2441, estimatedMinor: 4_000 },
  ],
  totals: { orders: 3, revenueMinor: 286_800, contributionMinor: 70_000, marginBp: 2441, estimatedMinor: 4_000, allocatedMinor: 0 },
  rowCap: 2000,
  truncated: false,
}

const ORDER = {
  orderKey: 'ORDER:9104',
  orderId: '9104',
  orderNumber: '#SB9104',
  channel: 'SHOPIFY',
  outcome: 'DELIVERED',
  currency: 'EGP',
  totalMarginMinor: 30_000,
  paymentMethod: 'CARD',
  paymentClass: 'PREPAID',
  provider: NILE,
  totals: { marginBp: 2193 },
  lines: [
    {
      lineKey: 'l1',
      sku: 'SB-OIL',
      qty: 1,
      deliveredQty: 1,
      contributionMinor: 30_000,
      components: [
        { component: 'REVENUE', provenance: 'ACTUAL', amountMinor: 136_800, sources: [{ type: 'EVENT', ref: 'OrderDelivered:s1', amountMinor: 136_800 }] },
        { component: 'COGS', provenance: 'ACTUAL', amountMinor: -90_000, sources: [] },
        { component: 'SHIPPING_FEE', provenance: 'ESTIMATED', amountMinor: -6_700, sources: [] },
        { component: 'PAYMENT_FEE', provenance: 'ACTUAL', amountMinor: -10_100, sources: [] },
      ],
    },
  ],
}

let restoreMedia: () => void
beforeAll(() => {
  restoreMedia = stubMatchMedia()
})
afterAll(() => restoreMedia())
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('profitability model', () => {
  it('reads cube rows, labels subtotals and builds row test ids', () => {
    const rows = cubeRows(REPORT)
    expect(rows).toHaveLength(4)
    expect(keyLabel(rows[0], 'provider')).toBe('NILE')
    expect(rowTestId(rows[0], ['provider', 'paymentMethod'])).toBe('profitability-row-NILE|COD')
    expect(rowTestId(rows[3], ['provider', 'paymentMethod'])).toBe('profitability-row-All|All')
    expect(keyLabel(toCubeRow({ keys: { region: null }, grouping: { region: false } }), 'region')).toBe('(none)')
  })

  it('formats margins, measures and query parameters', () => {
    expect(marginPercent(2441)).toBe('24.41%')
    expect(marginPercent(null)).toBeNull()
    expect(measureOf('SHIPPING_FEE')).toBe('shippingFeeMinor')
    expect(
      marginQueryParams({ from: '2026-09-01', to: '2026-12-02', dateBasis: 'ORDER', dims: ['provider', 'paymentMethod'], mode: 'CUBE', provenance: ['ACTUAL', 'ESTIMATED', 'ALLOCATED'] }),
    ).toEqual({ from: '2026-09-01', to: '2026-12-02', dateBasis: 'ORDER', dims: 'provider,paymentMethod', mode: 'CUBE' })
    expect(marginQueryParams({ from: 'a', to: 'b', dateBasis: 'ORDER', dims: ['sku'], mode: 'GROUP', provenance: ['ACTUAL'] }).provenance).toEqual(['ACTUAL'])
  })

  it('sums the bars per first dimension from the detail rows', () => {
    expect(contributionBars(cubeRows(REPORT), ['provider', 'paymentMethod'])).toEqual([{ label: 'NILE', minor: 70_000 }])
  })

  it('merges order components with ESTIMATED winning', () => {
    const lines = orderLines(ORDER)
    expect(orderComponents(lines).map((c) => `${c.component}:${c.provenance}`)).toEqual(['REVENUE:ACTUAL', 'COGS:ACTUAL', 'SHIPPING_FEE:ESTIMATED', 'PAYMENT_FEE:ACTUAL'])
  })
})

describe('profitability screens', () => {
  it('renders subtotal rows from the grouping flags', () => {
    renderPage(<MarginTable rows={cubeRows(REPORT)} dims={['provider', 'paymentMethod']} currency="EGP" />)
    const table = screen.getByTestId('profitability-table')
    const detail = within(table).getByTestId('profitability-row-NILE|COD')
    expect(detail.getAttribute('data-subtotal')).toBeNull()
    expect(within(table).getByTestId('profitability-row-NILE|All').getAttribute('data-subtotal')).toBe('true')
    expect(within(detail).getByTestId('profitability-row-margin').textContent).toBe('26.67%')
  })

  it('shows the explorer with the estimated banner and the order drawer with provenance chips', async () => {
    const calls = mockApi({
      'GET /api/demo/clock': () => ({ asOfDate: '2026-12-02', entityTimeZone: 'Africa/Cairo', nextBusinessDay: '2026-12-03' }),
      'GET /api/profitability/margins': () => REPORT,
      'GET /api/profitability/orders/ORDER%3A9104': () => ORDER,
      'GET /api/profitability/orders/ORDER:9104': () => ORDER,
    })
    renderPage(<ProfitabilityPage />, { path: '/app/profitability/orders/ORDER%3A9104', pattern: '/app/profitability/orders/:orderKey' })
    await screen.findByTestId('profitability-table')
    expect(screen.getByTestId('profitability-estimated-banner')).toBeTruthy()
    const margins = calls.find((c) => c.path === '/api/profitability/margins')
    expect(margins?.query.get('dims')).toBe('provider,paymentMethod')
    const chip = await screen.findByTestId('profitability-order-provenance-SHIPPING_FEE')
    expect(chip.getAttribute('data-state')).toBe('ESTIMATED')
    expect(screen.getByTestId('profitability-order-provenance-REVENUE').getAttribute('data-state')).toBe('ACTUAL')
    expect(screen.getByTestId('profitability-order-provenance-PAYMENT_FEE').getAttribute('data-state')).toBe('ACTUAL')
    expect(screen.getByTestId('profitability-order-drawer')).toBeTruthy()
  })
})

describe('landed costs', () => {
  it('keeps the latest LANDED row per SKU and consignment', () => {
    const rows = landedRows({
      items: [
        {
          id: 'p1',
          nameEn: 'Serum',
          sku: 'SB-SRM-001',
          costCurrency: 'SAR',
          costHistory: [
            { effectiveFrom: '2026-11-22', revision: 1, unitCostMinor: 3220, source: 'LANDED', consignmentRef: 'CN-SA-2026-007', components: {} },
            {
              effectiveFrom: '2026-12-02',
              revision: 1,
              unitCostMinor: 4372,
              source: 'LANDED',
              consignmentRef: 'CN-SA-2026-007',
              components: { base: { previousCostMinor: 3840, onHandQty: 85 }, goods: { qty: 240 }, allocations: [{ component: 'FREIGHT', allocatedMinor: 218_000, bills: [{ billNumber: 'RSF-INV-2026-1187' }] }] },
            },
            { effectiveFrom: '2026-09-01', revision: 1, unitCostMinor: 3840, source: 'MANUAL', consignmentRef: null },
          ],
        },
      ],
    })
    expect(rows).toEqual([
      {
        sku: 'SB-SRM-001',
        consignmentRef: 'CN-SA-2026-007',
        effectiveFrom: '2026-12-02',
        previousCostMinor: 3840,
        onHandQty: 85,
        consignmentQty: 240,
        allocations: [{ component: 'FREIGHT', allocatedMinor: 218_000, bills: ['RSF-INV-2026-1187'] }],
        newCostMinor: 4372,
        currency: 'SAR',
      },
    ])
  })
})
