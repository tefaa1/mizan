import { describe, expect, it } from 'vitest'
import { AMBIGUOUS_GROUP, LEFTOVER_CANDIDATES, LINES, manualGroup, SUBSET_GROUP } from './fixtures'
import { groupBankItems, reconcile, reconciliationPath } from './reconciliation-model'
import { approveBlock, connectionsOf, holdsLease, planAllocations, reviewQueueOf, rightRowsOf, testIdQualifier } from './workbench-model'

const ANALYST = '00000000-0000-0000-0002-000000000004'
const MANAGER = '00000000-0000-0000-0002-000000000002'

describe('workbench model', () => {
  it('qualifies business keys as SPEC 7 test ids', () => {
    expect(testIdQualifier('REMIT:NILE:NE-20261101')).toBe('remit-nile-ne-20261101')
    expect(testIdQualifier('SWF-2026 10:A')).toBe('swf-2026-10-a')
  })

  it('draws one line per remittance of a subset-sum match, solid once approved', () => {
    const connections = connectionsOf(SUBSET_GROUP)
    expect(connections).toHaveLength(3)
    expect(connections.every((connection) => connection.kind === 'confirmed')).toBe(true)
    expect(connections.map((connection) => connection.to)).toEqual([
      'item:REMIT:NILE:NE-20261104',
      'item:REMIT:NILE:NE-20261108',
      'item:REMIT:NILE:NE-20261111',
    ])
    expect(connectionsOf(AMBIGUOUS_GROUP)[0].kind).toBe('proposed')
  })

  it('draws a line per bank line when two transfers settle one item', () => {
    const split = {
      ...manualGroup(),
      bankLines: [
        { bankLineId: 'a', amountMinor: 100 },
        { bankLineId: 'b', amountMinor: 200 },
      ],
    }
    expect(connectionsOf(split).map((connection) => connection.from)).toEqual(['line:a', 'line:b'])
  })

  it('allocates picked candidates in order, up to the bank amount', () => {
    const [exact, larger] = LEFTOVER_CANDIDATES.candidates ?? []
    expect(planAllocations(532_524, [exact])).toEqual([{ accountKey: 'REMITTANCE_IN_TRANSIT', openItemKey: 'REMIT:NILE:NE-20261101', amountMinor: 532_524 }])
    expect(planAllocations(532_524, [larger]).map((allocation) => allocation.amountMinor)).toEqual([532_524])
    expect(planAllocations(-15_000, [{ ...exact, availableMinor: -20_000 }])[0].amountMinor).toBe(-15_000)
  })

  it('never lets the proposer approve (segregation of duties)', () => {
    expect(approveBlock(manualGroup(), ANALYST, true)).toBe('segregation')
    expect(approveBlock(manualGroup(), MANAGER, true)).toBeNull()
    expect(approveBlock(manualGroup(), MANAGER, false)).toBe('permission')
    expect(approveBlock(AMBIGUOUS_GROUP, MANAGER, true)).toBe('ambiguous')
    expect(approveBlock(SUBSET_GROUP, MANAGER, true)).toBe('not-proposed')
  })

  it('knows when the review lease is the caller’s', () => {
    const now = Date.parse('2026-12-02T09:05:00Z')
    expect(holdsLease(manualGroup({ claimedBy: MANAGER, claimExpiresAt: '2026-12-02T09:20:00Z' }), MANAGER, now)).toBe(true)
    expect(holdsLease(manualGroup({ claimedBy: MANAGER, claimExpiresAt: '2026-12-02T09:00:00Z' }), MANAGER, now)).toBe(false)
    expect(holdsLease(manualGroup({ claimedBy: ANALYST }), MANAGER, now)).toBe(false)
  })

  it('queues proposals for checkers but not ambiguous ones', () => {
    const waiting = {
      ...LINES[2],
      state: 'PROPOSED' as const,
      matchGroup: { id: 'g9', state: 'PROPOSED' as const, ambiguous: false, strategy: 'MANUAL' as const },
    }
    expect(reviewQueueOf([...LINES, waiting]).map((line) => line.matchGroup?.id)).toEqual(['g9'])
  })

  it('lists the group’s items before the candidates, without duplicates', () => {
    const rows = rightRowsOf(manualGroup(), LEFTOVER_CANDIDATES.candidates ?? [])
    expect(rows.map((row) => `${row.kind}:${row.key}`)).toEqual(['allocation:REMIT:NILE:NE-20261101', 'candidate:REMIT:NILE:NE-20261122'])
  })
})

describe('reconciliation model', () => {
  it('checks bank - bank not in book + book not in bank - book', () => {
    const result = reconcile({ bankBalanceMinor: 45_142_245, bankNotInBookMinor: 3_363_462, bookNotInBankMinor: 0, bookBalanceMinor: 41_778_783, unexplainedDifferenceMinor: 0 })
    expect(result).toEqual({ adjustedBankMinor: 41_778_783, computedMinor: 0, consistent: true })
    expect(reconcile({ bankBalanceMinor: 100, bankNotInBookMinor: 0, bookNotInBankMinor: 0, bookBalanceMinor: 90, unexplainedDifferenceMinor: 0 }).consistent).toBe(false)
  })

  it('groups outstanding bank lines by type with totals', () => {
    const groups = groupBankItems([
      { bankLineId: '1', amountMinor: 532_524, state: 'UNMATCHED' },
      { bankLineId: '2', amountMinor: 2_830_938, state: 'PROPOSED' },
      { bankLineId: '3', amountMinor: 100, state: 'UNMATCHED' },
    ])
    expect(groups).toEqual([
      { type: 'UNMATCHED', items: expect.any(Array), totalMinor: 532_624 },
      { type: 'PROPOSED', items: expect.any(Array), totalMinor: 2_830_938 },
    ])
  })

  it('links to an account and date', () => {
    expect(reconciliationPath('abc', '2026-11-30')).toBe('/app/reconciliation?account=abc&asOf=2026-11-30')
    expect(reconciliationPath('')).toBe('/app/reconciliation')
  })
})
