// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { mockApi, pageOf, renderPage, stubMatchMedia } from '@/features/banking/testing'
import { stubLayout } from '@/test/dom'
import type { ProviderContractResponse } from './api'
import { bandLabel, changedTerms, liabilityTypes, rateGrid, rateSheets, withRate } from './contract-model'
import { SWIFT_TERMS } from './fixtures'
import { ProvidersPage } from './ProvidersPage'

const SWIFT_ID = '00000000-0000-0000-0003-000000000101'
const SHIPHUB_ID = '00000000-0000-0000-0003-000000000103'

const SWIFT = {
  id: SWIFT_ID,
  code: 'SWIFT',
  kind: 'COURIER' as const,
  nameEn: 'Swift Courier (fictional)',
  nameAr: 'سويفت كورير (شركة وهمية)',
  carriers: [],
  currentContract: { contractId: 'c1', version: 1, effectiveFrom: '2024-01-01', currency: 'EGP', payoutCadence: 'MONTHLY' as const },
  lag: { expectedBd: 25, graceBd: 3 },
}
const SHIPHUB = {
  id: SHIPHUB_ID,
  code: 'SHIPHUB',
  kind: 'AGGREGATOR' as const,
  nameEn: 'ShipHub (fictional)',
  nameAr: 'شيب هب (شركة وهمية)',
  carriers: ['LOTUS', 'CANAL'],
  currentContract: { contractId: 'c3', version: 1, effectiveFrom: '2026-11-01', currency: 'EGP', payoutCadence: 'WEEKLY' as const },
  lag: { expectedBd: 5, graceBd: 2 },
}

function swiftContract(overrides: Partial<ProviderContractResponse> = {}): ProviderContractResponse {
  return {
    contractId: 'c1',
    providerPartyId: SWIFT_ID,
    providerCode: 'SWIFT',
    kind: 'COURIER',
    version: 1,
    latestVersion: 1,
    effectiveFrom: '2024-01-01',
    terms: SWIFT_TERMS,
    versions: [{ contractId: 'c1', version: 1, effectiveFrom: '2024-01-01', inForce: true }],
    ...overrides,
  }
}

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

describe('contract model', () => {
  it('lays the rate card out by zone and weight band', () => {
    expect(rateSheets(SWIFT_TERMS)).toEqual([{ feeType: 'DELIVERY', service: 'STANDARD' }])
    const grid = rateGrid(SWIFT_TERMS, 'DELIVERY', 'STANDARD')
    expect(grid.zones).toEqual(['CAIRO', 'ALEX', 'DELTA', 'CANAL', 'UPPER'])
    expect(grid.bands).toEqual([1000, 2000, 3000])
    expect(grid.cell('CAIRO', 1000)).toBe(4500)
    expect(grid.cell('UPPER', 3000)).toBe(9000)
    expect(bandLabel(1000)).toBe('≤ 1 kg')
    expect(bandLabel(500)).toBe('≤ 500 g')
  })

  it('lists the liability rules with the default last and reports changed terms', () => {
    expect(liabilityTypes(SWIFT_TERMS)).toEqual(['DELIVERED_NOT_REMITTED', 'LOST_PARCEL', 'DEFAULT'])
    const edited = { ...SWIFT_TERMS, rateCard: withRate(SWIFT_TERMS.rateCard, { zone: 'CAIRO', maxGrams: 1000, feeType: 'DELIVERY', service: 'STANDARD' }, 5000), codFee: { ...SWIFT_TERMS.codFee, rateBp: 120 } }
    expect(changedTerms(SWIFT_TERMS, edited)).toEqual(['codFee.rateBp', 'rateCard[CAIRO,1000,DELIVERY,STANDARD]'])
    expect(changedTerms(SWIFT_TERMS, structuredClone(SWIFT_TERMS))).toEqual([])
  })
})

describe('providers and contracts screen', () => {
  it('lists providers with the aggregator’s carriers and shows a contract’s rate card, caps and windows', async () => {
    mockApi({
      'GET /api/providers': () => pageOf([SHIPHUB, SWIFT]),
      [`GET /api/providers/${SWIFT_ID}/contract`]: () => ({ body: swiftContract(), etag: '"1"' }),
    })
    renderPage(<ProvidersPage />, { persona: 'analyst', path: '/app/providers' })

    const shiphub = await screen.findByTestId('providers-row-shiphub')
    expect(within(shiphub).getByText('LOTUS, CANAL')).toBeTruthy()
    expect(within(shiphub).getByText('شيب هب (شركة وهمية)').getAttribute('dir')).toBe('auto')

    fireEvent.click(await screen.findByTestId('providers-row-swift'))
    const cell = await screen.findByTestId('providers-rate-delivery-cairo-1000')
    expect(cell.querySelector('[data-minor="4500"]')).toBeTruthy()
    const cap = screen.getByTestId('providers-liability-delivered-not-remitted')
    expect(cap.querySelector('[data-minor="200000"]')?.getAttribute('data-currency')).toBe('EGP')
    expect(screen.getByTestId('providers-window-delivered-not-remitted').textContent).toBe('60 business days')
    expect(screen.getByTestId('providers-terms').textContent).toMatch(/1% of the collected amount, min 5\.00, max 50\.00/)
    expect(screen.queryByTestId('providers-new-version')).toBeNull()
  })

  it('creates a new version with If-Match on the latest version', async () => {
    let saved: unknown
    const calls = mockApi({
      'GET /api/providers': () => pageOf([SWIFT]),
      'GET /api/demo/clock': () => ({ asOfDate: '2026-12-02', entityTimeZone: 'Africa/Cairo', nextBusinessDay: '2026-12-03' }),
      [`GET /api/providers/${SWIFT_ID}/contract`]: (call) =>
        call.query.get('version') === '2'
          ? swiftContract({ version: 2, latestVersion: 2, effectiveFrom: '2026-12-15' })
          : { body: swiftContract(), etag: '"1"' },
      [`PUT /api/providers/${SWIFT_ID}/contract`]: (call) => {
        saved = call.body
        return { status: 201, body: swiftContract({ version: 2, latestVersion: 2, effectiveFrom: '2026-12-15' }), etag: '"2"' }
      },
    })
    renderPage(<ProvidersPage />, { persona: 'finance_manager', path: `/app/providers?provider=${SWIFT_ID}` })

    fireEvent.click(await screen.findByTestId('providers-new-version'))
    const editor = await screen.findByTestId('providers-editor')
    expect((within(editor).getByTestId('providers-save') as HTMLButtonElement).disabled).toBe(true)
    fireEvent.change(within(editor).getByTestId('providers-edit-rate-delivery-cairo-1000'), { target: { value: '50.00' } })
    expect(within(editor).getByTestId('providers-changes').textContent).toBe('1 change')
    fireEvent.change(within(editor).getByTestId('providers-effective-from'), { target: { value: '2026-12-15' } })
    fireEvent.change(within(editor).getByTestId('providers-reason'), { target: { value: 'Rate review December 2026' } })
    fireEvent.click(within(editor).getByTestId('providers-save'))

    await waitFor(() => expect(saved).toBeDefined())
    const put = calls.find((call) => call.method === 'PUT')
    expect(put?.headers['If-Match']).toBe('"1"')
    const body = saved as { effectiveFrom: string; reason: string; kind: string; terms: typeof SWIFT_TERMS }
    expect(body.effectiveFrom).toBe('2026-12-15')
    expect(body.kind).toBe('COURIER')
    expect(body.terms.rateCard[0]).toEqual({ zone: 'CAIRO', maxGrams: 1000, service: 'STANDARD', feeType: 'DELIVERY', amountMinor: 5000 })
    expect(body.terms.rateCard[1].amountMinor).toBe(5500)
    await waitFor(() => expect(screen.queryByTestId('providers-editor')).toBeNull())
  })
})
