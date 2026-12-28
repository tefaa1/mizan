// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { mockApi, pageOf, renderPage, SEED_USERS, stubMatchMedia } from '@/features/approvals/testing'
import { type AuditEvent, auditCsv, csvCell } from '@/features/audit/api'
import { AuditPage } from '@/features/audit/AuditPage'
import { stubLayout } from '@/test/dom'

const EVENTS: AuditEvent[] = [
  { id: 'e1', at: '2026-12-02T09:30:00Z', actorKind: 'HUMAN', actorUserId: SEED_USERS.finance_manager.id, actorName: 'Tarek Mansour', action: 'approval.approved', entityType: 'approval_request', entityId: '7b0c6a51-3f7e-4c38-9d4e-2a91f0c1d001', summary: 'Approved the go-live of EG01' },
  { id: 'e2', at: '2026-12-02T09:31:00Z', actorKind: 'SYSTEM', action: 'ledger.journal_posted', entityType: 'journal', entityId: 'j1', summary: '=HYPERLINK("x")' },
  { id: 'e3', at: '2026-12-02T09:32:00Z', actorKind: 'RULE', action: 'banking.match_auto_approved', entityType: 'match_group', entityId: 'm1', summary: 'تحويل من سويفت' },
]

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

describe('audit log', () => {
  it('escapes formula cells in the CSV export', () => {
    expect(csvCell('=SUM(A1)')).toBe(`"'=SUM(A1)"`)
    expect(csvCell('+1')).toBe(`"'+1"`)
    expect(csvCell('plain')).toBe('plain')
    expect(csvCell('a,"b"')).toBe('"a,""b"""')
    // leading spaces do not hide a formula (the server's CsvSafe rule), nor does a leading line feed
    expect(csvCell(' =HYPERLINK("http://x","y")')).toBe(`"' =HYPERLINK(""http://x"",""y"")"`)
    expect(csvCell('   @cmd')).toBe(`"'   @cmd"`)
    expect(csvCell('\n=1+1')).toBe(`"'\n=1+1"`)
    expect(csvCell(' plain')).toBe(' plain')
    const lines = auditCsv(EVENTS).split('\r\n')
    expect(lines).toHaveLength(4)
    expect(lines[2]).toContain(`"'=HYPERLINK(""x"")"`)
  })

  it('lists events with actor kinds and filters through the URL', async () => {
    const calls = mockApi({ 'GET /api/audit-events': () => pageOf(EVENTS) })
    const { router } = renderPage(<AuditPage />, { path: '/app/audit?actorKind=HUMAN', persona: 'auditor' })
    const row = await screen.findByTestId('audit-row-e1')
    expect(within(row).getByText('Tarek Mansour')).toBeTruthy()
    expect(calls[0].query.get('actorKind')).toBe('HUMAN')
    expect(screen.getByTestId('audit-row-e3').textContent).toContain('Rule')
    fireEvent.change(screen.getByTestId('audit-action-filter'), { target: { value: 'demo.reset' } })
    fireEvent.blur(screen.getByTestId('audit-action-filter'))
    await waitFor(() => expect(router.state.location.search).toContain('action=demo.reset'))
    expect(screen.getByTestId('audit-export-csv')).toBeTruthy()
  })
})
