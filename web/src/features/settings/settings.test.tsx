// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { mockApi, renderPage, SEED_ENTITY_ID, stubMatchMedia } from '@/features/approvals/testing'
import { approvalRules, type CurrentEntity, futureHolidays } from '@/features/settings/api'
import { SettingsPage } from '@/features/settings/SettingsPage'

/** EG01 of the seed (platform.md 10): FINANCE_OPS, EGP, Africa/Cairo, Fri+Sat weekend, business date 2026-12-02. */
const ENTITY: CurrentEntity = {
  businessDate: '2026-12-02',
  entity: {
    id: SEED_ENTITY_ID,
    code: 'EG01',
    nameEn: 'Sahra Botanicals (fictional)',
    nameAr: 'صحراء للنباتات',
    mode: 'FINANCE_OPS',
    functionalCurrency: 'EGP',
    timeZone: 'Africa/Cairo',
    countryPack: 'EG',
    cutOverDate: '2026-11-01',
    openingPeriodEnd: '2026-10-31',
    goLiveState: 'IMPORTED',
    version: 3,
  },
  calendar: {
    id: '00000000-0000-0000-0001-000000000001',
    code: 'EG',
    nameEn: 'Egypt',
    weekendDays: [5, 6],
    holidays: [
      { date: '2026-10-06', nameEn: 'Armed Forces Day', nameAr: 'عيد القوات المسلحة' },
      { date: '2027-01-07', nameEn: 'Coptic Christmas', nameAr: 'عيد الميلاد المجيد' },
    ],
    verifyNote: 'Islamic holidays move with the moon sighting.',
  },
  approvalMatrix: [
    { policyId: 'pw', subjectType: 'WRITE_OFF', state: 'ACTIVE', version: 1, effectiveFrom: '2026-01-01', rules: { levels: [{ level: 1, permission: 'writeoffs:approve', maxAmountMinor: 500_000 }, { level: 2, permission: 'approvals:final' }] } as never },
    { policyId: 'pm', subjectType: 'MATCH', state: 'ACTIVE', version: 1, effectiveFrom: '2026-01-01', rules: { levels: [{ level: 1, permission: 'matches:approve' }], autoApproveCeilingMinor: 2_000_000 } as never },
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

describe('settings helpers', () => {
  it('reads approval rules leniently and keeps only future holidays', () => {
    expect(approvalRules({ levels: [{ level: 2, permission: 'b' }, { level: 1, permission: 'a', maxAmountMinor: 5 }] })).toEqual({
      levels: [{ level: 1, permission: 'a', maxAmountMinor: 5 }, { level: 2, permission: 'b', maxAmountMinor: null }],
      autoApproveCeilingMinor: null,
    })
    expect(approvalRules('nonsense')).toEqual({ levels: [], autoApproveCeilingMinor: null })
    expect(futureHolidays(ENTITY.calendar?.holidays ?? [], '2026-12-02').map((holiday) => holiday.date)).toEqual(['2027-01-07'])
  })
})

describe('settings screen', () => {
  it('shows entity, mode, weekend, holidays, the approval matrix and AI as off without a control', async () => {
    mockApi({ 'GET /api/entities/current': () => ({ body: ENTITY, etag: '"3"' }) })
    renderPage(<SettingsPage />, { path: '/app/settings', persona: 'admin' })
    expect((await screen.findByTestId('settings-mode')).getAttribute('data-state')).toBe('FINANCE_OPS')
    const weekend = screen.getByTestId('settings-weekend')
    expect(Array.from(weekend.querySelectorAll('[data-weekend="true"]')).map((day) => day.textContent?.split(' ·')[0])).toEqual(['Friday', 'Saturday'])
    expect(within(screen.getByTestId('settings-holiday-2026-10-06')).getByText('Past')).toBeTruthy()
    expect(within(screen.getByTestId('settings-holiday-2026-10-06')).queryByRole('button')).toBeNull()
    expect(within(screen.getByTestId('settings-holiday-2027-01-07')).getByRole('button', { name: 'Remove Coptic Christmas' })).toBeTruthy()
    const writeOff = screen.getByTestId('settings-policy-WRITE_OFF')
    expect(writeOff.textContent).toContain('writeoffs:approve')
    expect(writeOff.querySelector('[data-minor]')?.getAttribute('data-minor')).toBe('500000')
    expect(screen.getByTestId('settings-policy-MATCH').textContent).toContain('20,000.00')
    expect(screen.getByTestId('settings-ai-state').getAttribute('data-state')).toBe('OFF')
    expect(document.querySelector('[data-ai-control]')).toBeNull()
  })

  it('removes a future holiday with If-Match and the remaining future list', async () => {
    const calls = mockApi({
      'GET /api/entities/current': () => ({ body: ENTITY, etag: '"3"' }),
      [`PUT /api/entities/${SEED_ENTITY_ID}/settings`]: () => ({ body: ENTITY, etag: '"4"' }),
    })
    renderPage(<SettingsPage />, { path: '/app/settings', persona: 'admin' })
    fireEvent.click(await screen.findByRole('button', { name: 'Remove Coptic Christmas' }))
    await waitFor(() => expect(calls.some((call) => call.method === 'PUT')).toBe(true))
    const put = calls.find((call) => call.method === 'PUT')
    expect(put?.headers['If-Match']).toBe('"3"')
    expect(put?.body).toEqual({ holidays: [] })
  })

  it('hides the holiday controls from a persona without admin:settings', async () => {
    mockApi({ 'GET /api/entities/current': () => ({ body: ENTITY, etag: '"3"' }) })
    renderPage(<SettingsPage />, { path: '/app/settings', persona: 'finance_manager' })
    await screen.findByTestId('settings-matrix')
    expect(screen.queryByTestId('settings-holiday-add')).toBeNull()
  })
})
