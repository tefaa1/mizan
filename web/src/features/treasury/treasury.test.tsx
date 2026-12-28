// @vitest-environment jsdom
import { cleanup, fireEvent, screen, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { AccuracyPage } from './AccuracyPage'
import { ForecastPage } from './ForecastPage'
import { cashPosition, forecast, NILE, weeks } from './fixtures'
import { GroupCashTile } from './GroupCashTile'
import { PositionPage } from './PositionPage'
import { mockApi, renderPage, stubMatchMedia } from './testing'

let restore: () => void
beforeEach(() => {
  restore = stubMatchMedia()
})
afterEach(() => {
  cleanup()
  restore()
  vi.unstubAllGlobals()
})

describe('treasury position', () => {
  it('lists money accounts with their book balance and the total', async () => {
    mockApi({ 'GET /api/treasury/cash-position': () => cashPosition })
    renderPage(<PositionPage />, { persona: 'treasurer', path: '/app/treasury' })
    const row = await screen.findByTestId('treasury-cash-row-PCB-EGP')
    expect(row.textContent).toContain('PCB current')
    expect(screen.getByTestId('treasury-cash-total').textContent).toContain('1,001,200.00')
    expect(screen.getByTestId('treasury-group-entity-sa01')).toBeTruthy()
  })

  it('the group tile names the rate source and date and says there are no eliminations', async () => {
    mockApi({ 'GET /api/treasury/cash-position': () => cashPosition })
    renderPage(<GroupCashTile />, { persona: 'owner', path: '/app' })
    const source = await screen.findByTestId('treasury-group-rate-source-sa01')
    expect(source.textContent).toContain('FX_MOCK, 2 Dec 2026')
    expect(screen.getByTestId('treasury-group-total').textContent).toContain('1,131,625.00')
    expect(screen.getByTestId('treasury-group-tile').textContent).toContain('No eliminations: entities are added, not consolidated')
  })
})

describe('treasury forecast', () => {
  it('shows 13 weeks with bands, payroll and VAT outflows, and the week drawer with overdue items', async () => {
    mockApi({ 'GET /api/treasury/forecast': () => forecast() })
    renderPage(<ForecastPage />, { persona: 'treasurer', path: '/app/treasury/forecast' })
    expect(await screen.findByTestId('treasury-forecast-chart')).toBeTruthy()
    expect(screen.getByTestId('treasury-week-13')).toBeTruthy()
    expect(screen.getByTestId('treasury-week-2-inflow-p50').textContent).toContain('11,000.00')
    expect(screen.getByTestId('treasury-outflow-PAYROLL-week-1').textContent).toContain('5,000.00')
    expect(screen.getByTestId('treasury-outflow-VAT-week-5')).toBeTruthy()
    fireEvent.click(screen.getByTestId('treasury-week-1'))
    const overdue = await screen.findByTestId('treasury-overdue-group')
    expect(within(overdue).getByTestId('treasury-item-SHIPMENT:NE300100001')).toBeTruthy()
  })

  it('compares base and varied P50 for the provider-delay scenario', async () => {
    const calls = mockApi({
      'GET /api/treasury/forecast': (call) =>
        call.query.get('delayProviderPartyId')
          ? forecast({
              scenario: { type: 'PROVIDER_DELAY', providerPartyId: NILE, providerCode: 'NILE', delayBusinessDays: 5, asOf: '2026-12-02', base: { weeks: weeks() }, varied: { weeks: weeks(true) }, seed: 1 },
            })
          : forecast(),
    })
    renderPage(<ForecastPage />, { persona: 'treasurer', path: '/app/treasury/forecast' })
    const provider = await screen.findByTestId('treasury-scenario-provider')
    fireEvent.change(provider, { target: { value: NILE } })
    expect((screen.getByTestId('treasury-scenario-days') as HTMLInputElement).value).toBe('5')
    fireEvent.click(screen.getByTestId('treasury-scenario-compare'))
    const base2 = await screen.findByTestId('treasury-scenario-week-2-base')
    expect(base2.textContent).toContain('8,000.00')
    expect(screen.getByTestId('treasury-scenario-week-2-varied').textContent).toContain('1,000.00')
    expect(screen.getByTestId('treasury-scenario-week-3-varied').textContent).toContain('9,000.00')
    const asked = calls.find((c) => c.query.get('delayProviderPartyId'))
    expect(asked?.query.get('delayBusinessDays')).toBe('5')
  })

  it('says so when there is no snapshot yet', async () => {
    mockApi({ 'GET /api/treasury/forecast': () => ({ status: 404, body: { title: 'Not found', status: 404, code: 'forecast_not_found' } }) })
    renderPage(<ForecastPage />, { persona: 'treasurer', path: '/app/treasury/forecast' })
    expect(await screen.findByText('No forecast snapshot yet')).toBeTruthy()
  })
})

describe('treasury accuracy', () => {
  it('lists runs with WAPE and labels simulated history', async () => {
    mockApi({ 'GET /api/treasury/forecast': () => forecast() })
    renderPage(<AccuracyPage />, { persona: 'treasurer', path: '/app/treasury/accuracy' })
    const row = await screen.findByTestId('treasury-accuracy-row-2026-11-15')
    expect(row.textContent).toContain('10.0%')
    expect(within(row).getByTestId('treasury-simulated-history')).toBeTruthy()
    fireEvent.click(row)
    expect(await screen.findByTestId('treasury-accuracy-drill-2026-11-15')).toBeTruthy()
  })
})
