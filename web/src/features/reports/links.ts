/** Links into the Reports screen (`/app/reports?tab=...`), shared by the cockpit and the reports themselves. */

export const REPORT_TABS = ['waterfall', 'aging', 'soa', 'reconciliation'] as const
export type ReportTab = (typeof REPORT_TABS)[number]

export function isReportTab(value: string | null): value is ReportTab {
  return (REPORT_TABS as readonly string[]).includes(value ?? '')
}

/** `/app/reports?tab=<tab>&...`; the waterfall is the default tab and needs no parameter. */
export function reportHref(tab: ReportTab, params: Record<string, string | null | undefined> = {}): string {
  const search = new URLSearchParams()
  if (tab !== 'waterfall') search.set('tab', tab)
  for (const [key, value] of Object.entries(params)) if (value) search.set(key, value)
  const query = search.toString()
  return query ? `/app/reports?${query}` : '/app/reports'
}

/** Print view of a statement of account (a print route under /app, without the shell). */
export function statementPrintHref(partyId: string, from: string | null, to: string | null): string {
  const search = new URLSearchParams()
  if (from) search.set('from', from)
  if (to) search.set('to', to)
  const query = search.toString()
  return `/app/reports/statement-of-account/${encodeURIComponent(partyId)}/print${query ? `?${query}` : ''}`
}
