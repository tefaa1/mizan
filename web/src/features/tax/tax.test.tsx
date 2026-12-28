// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { cursorOf, mockApi, renderPage, stubMatchMedia } from '@/features/banking/testing'
import { stubLayout } from '@/test/dom'
import { findingId } from './api'
import { EInvoicesPage } from './EInvoicesPage'
import { VatReturnPage } from './VatReturnPage'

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

const RETURN_ID = '01a27f3b-0000-7000-8000-000000000001'

function lockedReturn() {
  return {
    id: RETURN_ID,
    kind: 'VAT',
    periodCode: '2026-11',
    state: 'REVIEWED',
    netMinor: 700,
    currency: 'EGP',
    version: 2,
    boxes: [
      { box: 'O2', labelEn: 'Output VAT', labelAr: 'ضريبة المخرجات', amountMinor: 1400, byTaxCode: [{ taxCode: 'EG-VAT-14', amountMinor: 1400 }] },
      { box: 'I2', labelEn: 'Input VAT', labelAr: 'ضريبة المدخلات', amountMinor: 700, byTaxCode: [] },
    ],
  }
}

describe('tax feature', () => {
  it('names coverage findings by order number, then document uuid', () => {
    expect(findingId({ findingKey: 'k', type: 'DWD', orderNumber: '#SB7510' })).toBe('#SB7510')
    expect(findingId({ findingKey: 'k', type: 'DWO', documentRef: 'U1' })).toBe('U1')
    expect(findingId({ findingKey: 'k', type: 'AM' })).toBe('k')
  })

  it('lists received documents and switches to sent', async () => {
    const calls = mockApi({
      'GET /api/e-invoices': () => cursorOf([{ id: 'd1', internalId: 'DP-INV-2026-1187', issuerName: 'Delta Packaging', issuedOn: '2026-12-01', source: 'ETA_SYNC', netMinor: 2_840_000, vatMinor: 397_600, currency: 'EGP', status: 'VALID' }]),
    })
    renderPage(<EInvoicesPage />, { path: '/app/e-invoices' })
    expect(await screen.findByTestId('einvoice-row-DP-INV-2026-1187')).toBeTruthy()
    fireEvent.click(screen.getByTestId('einvoices-direction-SENT'))
    await waitFor(() => expect(calls.some((c) => c.query.get('direction') === 'SENT')).toBe(true))
  })

  it('locks a reviewed return with If-Match', async () => {
    const calls = mockApi({
      [`GET /api/vat-returns/${RETURN_ID}`]: () => lockedReturn(),
      [`POST /api/vat-returns/${RETURN_ID}/transitions`]: () => ({ ...lockedReturn(), state: 'LOCKED', version: 3, snapshotSha256Hex: 'ab'.repeat(32), snapshotVerified: true, ledgerTiesOut: true }),
    })
    renderPage(<VatReturnPage />, { path: `/app/vat-returns/${RETURN_ID}`, pattern: '/app/vat-returns/:id' })
    expect(await screen.findByTestId('vat-return-box-o2')).toBeTruthy()
    fireEvent.click(screen.getByTestId('vat-return-lock'))
    await waitFor(() => expect(screen.getByTestId('vat-return-state').getAttribute('data-state')).toBe('LOCKED'))
    const call = calls.find((c) => c.method === 'POST')
    expect(call?.body).toMatchObject({ to: 'LOCKED' })
    expect(call?.headers['If-Match']).toBe('"2"')
    expect(screen.getByTestId('vat-return-ties-out').getAttribute('data-state')).toBe('true')
  })

  it('shows the tax payment that a job requests after the lock', async () => {
    const locked = { ...lockedReturn(), state: 'LOCKED', version: 3, paymentOpenItemKey: 'TAX:VAT:2026-11' }
    let requested = false
    mockApi({
      [`GET /api/vat-returns/${RETURN_ID}`]: () =>
        requested ? { ...locked, settlementJournalId: 'j1', taxPayment: { paymentId: 'p1', state: 'REQUESTED' } } : locked,
    })
    renderPage(<VatReturnPage />, { path: `/app/vat-returns/${RETURN_ID}`, pattern: '/app/vat-returns/:id' })
    expect((await screen.findByTestId('vat-return-tax-payment')).getAttribute('data-state')).toBe('NONE')
    requested = true
    await waitFor(() => expect(screen.getByTestId('vat-return-tax-payment').getAttribute('data-state')).toBe('REQUESTED'), { timeout: 4_000 })
  })
})
