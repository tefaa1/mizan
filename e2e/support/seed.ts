/**
 * Facts of the seed story the tours rely on (SPEC 6.1-6.3, 6.5; personas from V2__platform_seed.sql). Values that the
 * API can tell us are read from the API in the tours; only what defines the story is fixed here.
 */

/**
 * Personas (PRODUCT 2, SPEC 3.4; r2a 9.1). Back-office personas open `/app`; the four portal personas (R2a) open
 * `/portal` in the same sandbox.
 */
export const PERSONAS = {
  owner: { name: 'Laila Farouk', title: 'Founder and CFO' },
  finance_manager: { name: 'Tarek Mansour', title: 'Finance Manager' },
  accountant: { name: 'Nadia Helmy', title: 'Accountant' },
  analyst: { name: 'Amir Saleh', title: 'Finance-ops Analyst' },
  treasurer: { name: 'Rania Gaber', title: 'Treasurer' },
  auditor: { name: 'Hossam Fikry', title: 'External Auditor' },
  admin: { name: 'Dina Wahba', title: 'Tenant Admin' },
  employee: { name: 'Youssef Kamel', title: 'Marketing Lead' },
  supplier: { name: 'Mahmoud Ezz', title: 'Delta Packaging (fictional supplier)' },
  employee2: { name: 'Salma Adel', title: 'Content Specialist' },
  supplier2: { name: 'Hany Samir', title: 'Cairo Print House (fictional supplier)' },
} as const

/** Personas whose app is the portal (`app_user.app = 'portal'`). */
export const PORTAL_PERSONAS: readonly string[] = ['employee', 'supplier', 'employee2', 'supplier2']

/** Demo scenarios (r2-integration 6.4, 8.1): the landing picker's `landing-scenario-<key>`. */
export const SCENARIOS = { goingLive: 'going-live', monthEnd: 'month-end' } as const
export type ScenarioKey = (typeof SCENARIOS)[keyof typeof SCENARIOS]

export type PersonaKey = keyof typeof PERSONAS

/** The R1 story: "going live today" (SPEC 6.1). */
export const SEED = {
  tenantName: 'Sahra Botanicals (fictional)',
  entity: {
    code: 'EG01',
    name: 'Sahra Botanicals Egypt (fictional)',
    mode: 'FINANCE_OPS',
    currency: 'EGP',
    timeZone: 'Africa/Cairo',
    calendar: 'EG',
  },
  /** Wednesday 2 December 2026: two business days after the last seeded month (Egypt's weekend is Friday-Saturday). */
  businessDate: '2026-12-02',
  cutOverDate: '2026-11-01',
  periods: { opening: 'OPENING', november: '2026-11', december: '2026-12' },
  /** Provider party codes (SPEC 6.1); ShipHub is an aggregator whose lines name LOTUS or CANAL. */
  providers: { swift: 'SWIFT', nile: 'NILE', shipHub: 'SHIPHUB', lotus: 'LOTUS', canal: 'CANAL' },
  moneyAccounts: { pcb: 'PCB-EGP', dtb: 'DTB-EGP' },
  /** MATCH policy auto-approve ceiling: EGP 500,000.00. */
  autoApproveCeilingMinor: 50_000_000,
  /** PRODUCT R1 step 12. */
  tourAdvanceBusinessDays: 10,
} as const

/** Sample files the R1 tour uploads (SPEC 6.3), served by GET /api/demo/files/{name}. */
export const SAMPLE_FILES = {
  /** Step 5: Swift's October statement, known layout (CSV with a TOTAL footer). */
  swiftOctober: 'swift-statement-2026-10.csv',
  /** Step 6: Nile's 26-30 Nov statement in its new, never-seen layout. */
  nileHardLayout: 'nile-statement-2026-11-26.xlsx',
  /** Step 7: corrected re-issue of Swift's October statement (same business key). */
  swiftOctoberRev2: 'swift-statement-2026-10-rev2.csv',
  /** Step 8: PCB's November bank statement (Egyptian-bank XLSX, Arabic narrations). */
  pcbNovember: 'pcb-statement-2026-11.xlsx',
  /** Step 11: Swift's answer to the claim (two ACCEPTED, one REJECTED with RTS-CONFIRMED). */
  swiftClaimResponse: 'swift-claim-response.csv',
} as const

export type SampleFileName = (typeof SAMPLE_FILES)[keyof typeof SAMPLE_FILES]
