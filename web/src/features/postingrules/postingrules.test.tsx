// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { mockApi, pageOf, renderPage } from '@/features/approvals/testing'
import { accountText, amountText, conditionText, defaultRuleset, keyText, type Ruleset, type RulesetSummary } from '@/features/postingrules/api'
import { PostingRulesPage } from '@/features/postingrules/PostingRulesPage'

const SYSTEM_V1: RulesetSummary = { id: 'rs-1', code: 'EG-SYSTEM', nameEn: 'Egypt system rules', kind: 'SYSTEM', purpose: 'STANDARD', state: 'SUPERSEDED', versionNo: 1, effectiveFrom: '2016-01-01', effectiveTo: '2026-10-31', ruleCount: 2, countryPack: 'EG' }
const SYSTEM_V2: RulesetSummary = { ...SYSTEM_V1, id: 'rs-2', state: 'ACTIVE', versionNo: 2, effectiveFrom: '2026-11-01', effectiveTo: undefined, definitionSha256: 'ab'.repeat(32) }
const OPENING: RulesetSummary = { id: 'rs-3', code: 'OPENING', kind: 'SYSTEM', purpose: 'OPENING', state: 'ACTIVE', versionNo: 1, effectiveFrom: '2016-01-01', ruleCount: 1 }

const DETAIL: Ruleset = {
  ...SYSTEM_V2,
  version: 1,
  rules: [
    { ruleId: 'order-delivered', eventType: 'OrderDelivered', description: 'Delivered {awb}', lineCount: 2, accounts: ['CASH_AT_COURIER', 'SALES'] },
    { ruleId: 'remittance-verified', eventType: 'RemittanceVerified', description: 'Remittance {statementKey}', lineCount: 1, accounts: ['REMITTANCE_IN_TRANSIT'] },
  ],
  definition: {
    format: 1,
    code: 'EG-SYSTEM',
    rules: [
      {
        id: 'order-delivered',
        event: 'OrderDelivered',
        lines: [
          { account: { systemKey: 'CASH_AT_COURIER' }, amount: { path: 'codFinalMinor' }, key: 'SHIPMENT:{awb}' },
          { forEach: 'lines', account: { systemKey: 'SALES' }, amount: { neg: { path: 'netMinor' } }, aggregate: true, taxCode: { path: 'taxCode' } },
        ],
      },
      {
        id: 'remittance-verified',
        event: 'RemittanceVerified',
        when: { gt: [{ path: 'netMinor' }, { const: 0 }] },
        lines: [{ account: { systemKey: 'REMITTANCE_IN_TRANSIT' }, amount: { path: 'netMinor' }, key: 'REMIT:{statementKey}', overflow: { account: { systemKey: 'PROVIDER_PAYABLE' }, key: 'OVERPAY:{statementKey}' } }],
      },
    ],
  } as unknown as Ruleset['definition'],
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('ruleset expressions', () => {
  it('prints accounts, amounts, keys and conditions readably', () => {
    expect(accountText({ systemKey: 'COURIER_FEES_{feeType}' })).toBe('S:COURIER_FEES_{feeType}')
    expect(accountText({ keyOf: { path: 'openItemKey' } })).toBe('keyOf(<openItemKey>)')
    expect(accountText({ systemKeyPath: 'accountKey' })).toBe('S:<accountKey>')
    expect(amountText({ neg: { sum: { over: 'lines', of: { path: 'amountMinor' } } } })).toBe('−(sum(lines: amountMinor))')
    expect(amountText({ add: [{ path: 'amountMinor' }, { path: 'vatMinor' }] })).toBe('amountMinor + vatMinor')
    expect(keyText({ path: 'openItemKey' })).toBe('<openItemKey>')
    expect(conditionText({ and: [{ gt: [{ path: 'netMinor' }, { const: 0 }] }, { exists: 'costMinor' }] })).toBe('(netMinor > 0) and exists(costMinor)')
    expect(conditionText({ in: [{ path: 'category' }, ['BANK_CHARGES', 'OWN_TRANSFER']] })).toBe('category in ["BANK_CHARGES", "OWN_TRANSFER"]')
    expect(conditionText({ not: { eq: [{ path: 'component' }, { const: 'FEE' }] } })).toBe('not (component = "FEE")')
  })

  it('opens the requested ruleset, else the active standard one', () => {
    expect(defaultRuleset([OPENING, SYSTEM_V1, SYSTEM_V2], null)?.id).toBe('rs-2')
    expect(defaultRuleset([OPENING, SYSTEM_V1, SYSTEM_V2], 'rs-1')?.id).toBe('rs-1')
  })
})

describe('posting rules viewer', () => {
  it('shows rulesets with versions and the active ruleset rules with their line templates', async () => {
    const calls = mockApi({ 'GET /api/posting-rulesets': () => pageOf([SYSTEM_V2, SYSTEM_V1, OPENING]), 'GET /api/posting-rulesets/rs-2': () => DETAIL })
    renderPage(<PostingRulesPage />, { path: '/app/posting-rules', persona: 'finance_manager' })
    expect((await screen.findByTestId('postingrules-state')).getAttribute('data-state')).toBe('ACTIVE')
    const rule = await screen.findByTestId('postingrules-rule-remittance-verified')
    expect(within(rule).getByText('netMinor > 0')).toBeTruthy()
    expect(within(rule).getByText('S:REMITTANCE_IN_TRANSIT')).toBeTruthy()
    expect(within(rule).getByText('Overflow to S:PROVIDER_PAYABLE [OVERPAY:{statementKey}]')).toBeTruthy()
    const delivered = screen.getByTestId('postingrules-rule-order-delivered')
    expect(within(delivered).getByText('−netMinor')).toBeTruthy()
    expect(within(delivered).getByText('Always')).toBeTruthy()
    expect(screen.getByRole('list', { name: 'Versions of EG-SYSTEM' })).toBeTruthy()
    fireEvent.change(screen.getByTestId('postingrules-filter'), { target: { value: 'remittance' } })
    await waitFor(() => expect(screen.queryByTestId('postingrules-rule-order-delivered')).toBeNull())
    expect(calls.some((call) => call.method !== 'GET')).toBe(false)
  })
})
