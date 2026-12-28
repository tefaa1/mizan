// @vitest-environment jsdom
import { cleanup, screen, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { CockpitPage } from '@/features/cockpit/CockpitPage'
import { toTileViews } from '@/features/cockpit/tiles'
import { COCKPIT, WATERFALL_TO_DATE } from '@/features/reports/fixtures'
import { mockApi, renderPage, stubMatchMedia } from '@/features/reports/testing'
import { stubLayout } from '@/test/dom'

let restoreLayout: () => void
let restoreMedia: () => void
beforeAll(() => {
  restoreLayout = stubLayout({ height: 480 })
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

describe('cockpit tiles', () => {
  it('orders the known tiles and keeps unknown ones with the API label', () => {
    const views = toTileViews([...COCKPIT.tiles, { key: 'refunds-overdue', label: 'Refunds overdue', count: 0 }], 'EGP')
    expect(views.map((view) => view.key)).toEqual([
      'cash-at-banks',
      'cash-at-couriers',
      'in-transit',
      'unexplained-cod-gap',
      'claims-expiring',
      'pending-approvals',
      'recovered-this-month',
      'refunds-overdue',
    ])
    expect(views.at(-1)?.label).toBe('Refunds overdue')
    expect(views.find((view) => view.key === 'claims-expiring')?.lead).toBe('count')
    expect(views.find((view) => view.key === 'unexplained-cod-gap')?.attention).toBe(true)
    expect(views.find((view) => view.key === 'recovered-this-month')?.attention).toBe(false)
  })
})

describe('cockpit page', () => {
  it('shows every tile with the exact minor units the API sent, and the to-date waterfall', async () => {
    const calls = mockApi({
      'GET /api/cockpit': () => COCKPIT,
      'GET /api/reports/waterfall': () => WATERFALL_TO_DATE,
    })
    renderPage(<CockpitPage />, { persona: 'analyst', path: '/app' })

    const couriers = await screen.findByTestId('cockpit-tile-cash-at-couriers')
    const money = couriers.querySelector('[data-minor]')
    expect(money?.getAttribute('data-minor')).toBe('41873520')
    expect(money?.getAttribute('data-currency')).toBe('EGP')
    expect(couriers.getAttribute('href')).toBe('/app/reports?tab=aging')
    expect(screen.getByTestId('cockpit-tile-unexplained-cod-gap').querySelector('[data-minor]')?.getAttribute('data-minor')).toBe('3231950')
    expect(screen.getByTestId('cockpit-tile-recovered-this-month').querySelector('[data-minor]')?.getAttribute('data-minor')).toBe('0')
    expect(within(screen.getByTestId('cockpit-tile-claims-expiring')).getByText('Nile FEE_OVERCHARGE closes within 5 business days')).toBeTruthy()
    expect(within(screen.getByTestId('cockpit-tile-pending-approvals')).getByTestId('cockpit-tile-pending-approvals-count').textContent).toBe('2')

    const section = await screen.findByTestId('cockpit-waterfall')
    const figure = await within(section).findByRole('figure')
    expect(figure.getAttribute('data-balanced')).toBe('true')
    expect(figure.querySelector('[data-bar="exchanges"]')).not.toBeNull()
    expect(figure.querySelector('[data-bar="return-pickups"]')).not.toBeNull()
    expect(figure.querySelector('[data-bar="unexplained"]')).not.toBeNull()
    expect(screen.getByTestId('cockpit-waterfall-drill-unexplained')).toBeTruthy()

    const waterfallCall = calls.find((call) => call.path === '/api/reports/waterfall')
    expect(waterfallCall?.query.has('period')).toBe(false)
    expect(document.querySelector('[data-ai-control]')).toBeNull()
  })

  it('shows the problem when the cockpit cannot load', async () => {
    mockApi({
      'GET /api/cockpit': () => ({ status: 500, body: { title: 'Internal error', status: 500, code: 'internal' } }),
      'GET /api/reports/waterfall': () => WATERFALL_TO_DATE,
    })
    renderPage(<CockpitPage />, { persona: 'owner', path: '/app' })
    expect(await screen.findByText('Could not load the cockpit')).toBeTruthy()
  })
})
