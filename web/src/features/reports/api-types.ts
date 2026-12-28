/**
 * Reporting DTOs of SPEC 5.8, used by the cockpit, reports and exports features (reporting lane). Every response type
 * is the generated OpenAPI schema (`npm run gen:api`); the screens import them from this file only. Generated members
 * are optional, so screens treat a missing member as "not computed".
 *
 * Amounts are integer minor units (`...Minor`) with an ISO `currency`; business dates are LocalDate strings.
 */
import type { components } from '@/api/schema'

type Schemas = components['schemas']

/** "2026-12-02" */
export type LocalDate = string

// GET /api/cockpit. Tile keys (kebab-case, stable; the UI renders `cockpit-tile-<key>`): cash-at-banks,
// cash-at-couriers, in-transit, unexplained-cod-gap, claims-expiring, pending-approvals, recovered-this-month.
export type CockpitTile = Schemas['CockpitTile']
export type Cockpit = Schemas['Cockpit']

/** Filters of GET /api/shipments that list the shipments behind a band (drill-down to orders; a UI-side model). */
export type ShipmentDrillFilter = {
  kind?: 'FORWARD' | 'EXCHANGE' | 'RETURN_PICKUP' | 'CASH_COLLECTION' | null
  moneyState?: string | null
  status?: string | null
  providerPartyId?: string | null
}

// GET /api/reports/waterfall?period=2026-11 (no period: since cut-over, to the business date). Band keys in order:
// exchanges, return-pickups, exchange-netting, fees, banked, recovered, written-off, unexplained.
export type WaterfallBand = Schemas['WaterfallBand']
export type WaterfallComponent = Schemas['WaterfallComponent']
export type WaterfallReport = Schemas['WaterfallReport']

// GET /api/reports/cash-at-courier-aging
export type AgingBucket = Schemas['AgingBucket']
export type AgingProviderRow = Schemas['AgingProviderRow']
export type CashAtCourierAging = Schemas['CashAtCourierAging']

// GET /api/reports/statement-of-account?partyId=&from=&to=
export type StatementOfAccountLine = Schemas['StatementOfAccountLine']
export type StatementOfAccount = Schemas['StatementOfAccount']

// GET /api/reports/reconciliation-status (GROUPING SETS rows: source null = grand total, strategy null = subtotal)
export type ReconciliationStatusRow = Schemas['ReconciliationStatusRow']
export type ReconciliationReviewQueue = Schemas['ReconciliationReviewQueue']
export type ReconciliationStatus = Schemas['ReconciliationStatus']

// POST /api/exports, GET /api/exports, GET /api/exports/{id} (with the tie-out)
export type ExportRequest = Schemas['ExportRequest']
export type ExportTarget = ExportRequest['target']
export type ExportTieOutRow = Schemas['ExportTieOutRow']
export type ExportExclusion = Schemas['ExportExclusion']
export type ExportTieOut = Schemas['ExportTieOut']
export type ExportJob = Schemas['ExportJob']

// GET /api/journal-feed?cursor= (CursorPage)
export type JournalFeedEntry = Schemas['JournalFeedEntry']
export type JournalFeedLine = Schemas['JournalFeedLine']
