/**
 * Realistic payloads for the disputes tests: Swift's three delivered-not-remitted parcels and the claim of tour steps
 * 10-11 (docs/spec/generator.md 7.1 and 7.4). Test-only; not imported by app code.
 */
import type { ClaimDto, ClaimLineDto, ExceptionDto } from './api'

export const SWIFT_ID = '00000000-0000-0000-0003-000000000101'
export const NILE_ID = '00000000-0000-0000-0003-000000000102'
export const CLAIM_ID = '7c000000-0000-4000-8000-000000000001'
export const EX_948 = '7e000000-0000-4000-8000-000000000948'
export const EX_970 = '7e000000-0000-4000-8000-000000000970'
export const EX_058 = '7e000000-0000-4000-8000-000000000058'
export const EX_NILE_FEE = '7e000000-0000-4000-8000-000000000783'

function dnr(id: string, awb: string, exposureMinor: number, triggerDate: string, deadlineDate: string, bd: number): ExceptionDto {
  const capped = exposureMinor > 200_000
  return {
    id,
    type: 'DELIVERED_NOT_REMITTED',
    state: 'OPEN',
    providerPartyId: SWIFT_ID,
    providerCode: 'SWIFT',
    awb,
    currency: 'EGP',
    component: 'COD',
    exposureMinor,
    claimableMinor: Math.min(exposureMinor, 200_000),
    liabilityRule: 'DECLARED_VALUE_CAPPED',
    liabilityCapMinor: 200_000,
    capped,
    triggerDate,
    raisedOn: '2026-11-12',
    deadlineDate,
    businessDaysToDeadline: bd,
    evidenceKey: `DELIVERED_NOT_REMITTED:SWIFT:${awb}`,
    summaryEn: `Delivered ${triggerDate}, not on any Swift remittance`,
    summaryAr: 'تم التسليم ولم يتم التحويل',
    recoveredMinor: 0,
    version: 1,
  }
}

export const EXCEPTIONS: ExceptionDto[] = [
  dnr(EX_948, 'SW40319948', 90_600, '2026-10-04', '2026-12-29', 18),
  dnr(EX_970, 'SW40319970', 77_700, '2026-10-05', '2026-12-30', 19),
  dnr(EX_058, 'SW40320058', 263_200, '2026-10-07', '2027-01-01', 21),
  {
    id: EX_NILE_FEE,
    type: 'FEE_OVERCHARGE',
    state: 'OPEN',
    providerPartyId: NILE_ID,
    providerCode: 'NILE',
    awb: 'NE7204107783',
    currency: 'EGP',
    component: 'FEE',
    feeType: 'DELIVERY',
    exposureMinor: 1_710,
    claimableMinor: 1_710,
    liabilityRule: 'FULL_EXPOSURE',
    triggerDate: '2026-11-08',
    raisedOn: '2026-11-08',
    deadlineDate: '2026-12-06',
    businessDaysToDeadline: 2,
    evidenceKey: 'FEE_OVERCHARGE:NILE:NE-20261104:NE7204107783:DELIVERY',
    summaryEn: 'Delivery fee 55.00 charged, 40.00 expected',
    version: 1,
  },
]

function claimLine(lineNo: number, exceptionId: string, awb: string, exposureMinor: number, overrides: Partial<ClaimLineDto> = {}): ClaimLineDto {
  return {
    lineNo,
    exceptionId,
    awb,
    exceptionType: 'DELIVERED_NOT_REMITTED',
    exceptionState: 'IN_CLAIM',
    component: 'COD',
    exposureMinor,
    claimedMinor: Math.min(exposureMinor, 200_000),
    liabilityCapMinor: 200_000,
    capped: exposureMinor > 200_000,
    decision: undefined,
    acceptedMinor: 0,
    recoveredMinor: 0,
    evidenceKey: `DELIVERED_NOT_REMITTED:SWIFT:${awb}`,
    triggerDate: '2026-10-04',
    deadlineDate: '2026-12-29',
    ...overrides,
  }
}

export function draftClaim(overrides: Partial<ClaimDto> = {}): ClaimDto {
  return {
    id: CLAIM_ID,
    number: 'CLM-2026-0001',
    state: 'DRAFT',
    providerPartyId: SWIFT_ID,
    providerCode: 'SWIFT',
    providerNameEn: 'Swift Courier (fictional)',
    providerNameAr: 'سويفت كورير (شركة وهمية)',
    currency: 'EGP',
    createdOn: '2026-12-02',
    periodStart: '2026-10-04',
    periodEnd: '2026-10-07',
    claimableMinor: 367_700,
    acceptedMinor: 0,
    recoveredMinor: 0,
    digits: 'LATIN',
    lines: [
      claimLine(1, EX_948, 'SW40319948', 90_600),
      claimLine(2, EX_970, 'SW40319970', 77_700),
      claimLine(3, EX_058, 'SW40320058', 263_200),
    ],
    recoveries: [],
    version: 1,
    ...overrides,
  }
}

/** After swift-claim-response.csv: two lines ACCEPTED, SW40320058 REJECTED RTS-CONFIRMED. */
export function respondedClaim(overrides: Partial<ClaimDto> = {}): ClaimDto {
  return draftClaim({
    state: 'RESPONDED',
    submittedOn: '2026-12-02',
    acknowledgedOn: '2026-12-02',
    providerReference: 'SWC-2026-1187',
    respondedOn: '2026-12-02',
    acceptedMinor: 168_300,
    lines: [
      claimLine(1, EX_948, 'SW40319948', 90_600, { decision: 'ACCEPTED', acceptedMinor: 90_600, exceptionState: 'ACCEPTED', decidedOn: '2026-12-02' }),
      claimLine(2, EX_970, 'SW40319970', 77_700, { decision: 'ACCEPTED', acceptedMinor: 77_700, exceptionState: 'ACCEPTED', decidedOn: '2026-12-02' }),
      claimLine(3, EX_058, 'SW40320058', 263_200, { decision: 'REJECTED', acceptedMinor: 0, reasonCode: 'RTS-CONFIRMED', exceptionState: 'REJECTED', decidedOn: '2026-12-02' }),
    ],
    version: 5,
    ...overrides,
  })
}
