/**
 * Realistic payloads for the banking tests: the PCB November statement of the seeded world (docs/spec/generator.md
 * 7.4). Test-only; not imported by app code.
 */
import type { BankLineDto, MatchCandidatesResponse, MatchGroupDto, MoneyAccountDto } from './api'

export const PCB_ID = '6a000000-0000-4000-8000-000000000001'
export const DTB_ID = '6a000000-0000-4000-8000-000000000002'
export const STATEMENT_ID = '4b000000-0000-4000-8000-0000000000b1'

export const LINE_SUBSET = '6b000000-0000-4000-8000-000000000005'
export const LINE_AMBIGUOUS = '6b000000-0000-4000-8000-000000000007'
export const LINE_LEFTOVER = '6b000000-0000-4000-8000-000000000009'

export const GROUP_SUBSET = '6c000000-0000-4000-8000-000000000005'
export const GROUP_AMBIGUOUS = '6c000000-0000-4000-8000-000000000007'
export const GROUP_MANUAL = '6c000000-0000-4000-8000-000000000009'
export const APPROVAL_MANUAL = '7b0c6a51-3f7e-4c38-9d4e-2a91f0c1d099'
export const JOURNAL_ID = '1d000000-0000-4000-8000-000000000042'

export const PCB: MoneyAccountDto = {
  id: PCB_ID,
  code: 'PCB-EGP',
  name: 'Pyramids Commercial Bank current account (fictional)',
  bankName: 'بنك الهرم التجاري (بنك وهمي)',
  kind: 'BANK',
  currency: 'EGP',
  ibanLast4: '5601',
  openingBalanceMinor: 38_002_509,
  openingDate: '2026-11-01',
  lastClosingBalanceMinor: 45_142_245,
  lastStatementEndDate: '2026-11-30',
  lastStatementId: STATEMENT_ID,
  unmatchedCount: 1,
  proposedCount: 1,
  statementGapMinor: 0,
  state: 'ACTIVE',
  version: 3,
}

export const DTB: MoneyAccountDto = {
  id: DTB_ID,
  code: 'DTB-EGP',
  name: 'Delta Trust Bank current account (fictional)',
  bankName: 'Delta Trust Bank (fictional)',
  kind: 'BANK',
  currency: 'EGP',
  openingBalanceMinor: 13_440_235,
  openingDate: '2026-11-01',
  lastClosingBalanceMinor: 32_596_586,
  lastStatementEndDate: '2026-11-30',
  unmatchedCount: 0,
  proposedCount: 0,
  state: 'ACTIVE',
  version: 2,
}

const NE04 = { accountKey: 'REMITTANCE_IN_TRANSIT', openItemKey: 'REMIT:NILE:NE-20261104', amountMinor: 1_010_069 }
const NE08 = { accountKey: 'REMITTANCE_IN_TRANSIT', openItemKey: 'REMIT:NILE:NE-20261108', amountMinor: 1_852_698 }
const NE11 = { accountKey: 'REMITTANCE_IN_TRANSIT', openItemKey: 'REMIT:NILE:NE-20261111', amountMinor: 748_209 }
const NE15 = { accountKey: 'REMITTANCE_IN_TRANSIT', openItemKey: 'REMIT:NILE:NE-20261115', amountMinor: 2_830_938 }
const NE18 = { accountKey: 'REMITTANCE_IN_TRANSIT', openItemKey: 'REMIT:NILE:NE-20261118', amountMinor: 2_830_938 }

export const SUBSET_GROUP: MatchGroupDto = {
  id: GROUP_SUBSET,
  moneyAccountId: PCB_ID,
  state: 'APPROVED',
  strategy: 'SUBSET_SUM',
  actorKind: 'RULE',
  ambiguous: false,
  currency: 'EGP',
  amountMinor: 3_610_976,
  allocatedMinor: 3_610_976,
  differenceMinor: 0,
  toleranceMinor: 100,
  valueDate: '2026-11-16',
  proposedBy: '00000000-0000-0000-0002-000000000099',
  proposedAt: '2026-12-02T08:41:10Z',
  approvedAt: '2026-12-02T08:41:10Z',
  searchComplete: true,
  bankLines: [{ bankLineId: LINE_SUBSET, lineNo: 5, amountMinor: 3_610_976, valueDate: '2026-11-16', narration: 'حوالة واردة - نايل إكسبريس للشحن' }],
  allocations: [NE04, NE08, NE11],
  alternatives: [],
  version: 2,
}

export const AMBIGUOUS_GROUP: MatchGroupDto = {
  id: GROUP_AMBIGUOUS,
  moneyAccountId: PCB_ID,
  state: 'PROPOSED',
  strategy: 'AMOUNT_DATE',
  actorKind: 'RULE',
  ambiguous: true,
  currency: 'EGP',
  amountMinor: 2_830_938,
  allocatedMinor: 2_830_938,
  differenceMinor: 0,
  valueDate: '2026-11-24',
  bankLines: [{ bankLineId: LINE_AMBIGUOUS, lineNo: 7, amountMinor: 2_830_938, valueDate: '2026-11-24', narration: 'حوالة واردة - نايل إكسبريس للشحن' }],
  allocations: [NE15],
  alternatives: [{ allocations: [NE18], differenceMinor: 0 }],
  version: 1,
}

export function manualGroup(overrides: Partial<MatchGroupDto> = {}): MatchGroupDto {
  return {
    id: GROUP_MANUAL,
    moneyAccountId: PCB_ID,
    state: 'PROPOSED',
    strategy: 'MANUAL',
    actorKind: 'HUMAN',
    ambiguous: false,
    currency: 'EGP',
    amountMinor: 532_524,
    allocatedMinor: 532_524,
    differenceMinor: 0,
    valueDate: '2026-11-30',
    proposedBy: '00000000-0000-0000-0002-000000000004',
    proposedAt: '2026-12-02T09:02:00Z',
    approvalRequestId: APPROVAL_MANUAL,
    approvalVersion: 1,
    bankLines: [{ bankLineId: LINE_LEFTOVER, lineNo: 9, amountMinor: 532_524, valueDate: '2026-11-30', narration: 'حواله وارده - نيل اكسبرس للشحن' }],
    allocations: [{ accountKey: 'REMITTANCE_IN_TRANSIT', openItemKey: 'REMIT:NILE:NE-20261101', amountMinor: 532_524 }],
    alternatives: [],
    version: 1,
    ...overrides,
  }
}

function line(id: string, lineNo: number, amountMinor: number, valueDate: string, narration: string, extra: Partial<BankLineDto>): BankLineDto {
  return {
    id,
    lineNo,
    statementId: STATEMENT_ID,
    moneyAccountId: PCB_ID,
    amountMinor,
    currency: 'EGP',
    bookingDate: valueDate,
    valueDate,
    narration,
    version: 1,
    state: 'UNMATCHED',
    ...extra,
  }
}

export const LINES: BankLineDto[] = [
  line(LINE_SUBSET, 5, 3_610_976, '2026-11-16', 'حوالة واردة - نايل إكسبريس للشحن', {
    state: 'MATCHED',
    matchGroup: { id: GROUP_SUBSET, state: 'APPROVED', strategy: 'SUBSET_SUM', actorKind: 'RULE', ambiguous: false, differenceMinor: 0, version: 2 },
  }),
  line(LINE_AMBIGUOUS, 7, 2_830_938, '2026-11-24', 'حوالة واردة - نايل إكسبريس للشحن', {
    state: 'PROPOSED',
    matchGroup: { id: GROUP_AMBIGUOUS, state: 'PROPOSED', strategy: 'AMOUNT_DATE', actorKind: 'RULE', ambiguous: true, differenceMinor: 0, version: 1 },
  }),
  line(LINE_LEFTOVER, 9, 532_524, '2026-11-30', 'حواله وارده - نيل اكسبرس للشحن', {}),
  line('6b000000-0000-4000-8000-000000000010', 10, -15_000, '2026-11-30', 'مصاريف إدارة حساب عن شهر نوفمبر 2026', {
    state: 'CATEGORIZED',
    category: 'BANK_CHARGES',
  }),
]

export const LEFTOVER_CANDIDATES: MatchCandidatesResponse = {
  bankLineId: LINE_LEFTOVER,
  amountMinor: 532_524,
  currency: 'EGP',
  valueDate: '2026-11-30',
  toleranceMinor: 100,
  candidates: [
    {
      rank: 1,
      openItemId: '5e000000-0000-4000-8000-000000000101',
      openItemKey: 'REMIT:NILE:NE-20261101',
      accountKey: 'REMITTANCE_IN_TRANSIT',
      accountCode: '1210',
      partyCode: 'NILE',
      openedOn: '2026-11-04',
      balanceMinor: 532_524,
      availableMinor: 532_524,
      amountDeltaMinor: 0,
      dateDistanceBd: 18,
      score: 0.53,
      reasons: ['amount'],
    },
    {
      rank: 2,
      openItemId: '5e000000-0000-4000-8000-000000000122',
      openItemKey: 'REMIT:NILE:NE-20261122',
      accountKey: 'REMITTANCE_IN_TRANSIT',
      accountCode: '1210',
      partyCode: 'NILE',
      openedOn: '2026-11-25',
      balanceMinor: 3_946_550,
      availableMinor: 3_946_550,
      amountDeltaMinor: -3_414_026,
      dateDistanceBd: 3,
      score: 0.21,
      reasons: ['party'],
    },
  ],
  suggestions: [],
}
