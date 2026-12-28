import { ChartColumn } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Reports (reporting lane). Screens: 20 Reports hub, plus the statement-of-account print view.
 * Routes mount under /app; nav entries appear for sessions holding their permission.
 * The central router and nav read this file: add routes and entries here, never in src/app.
 */
export const feature = defineFeature({
  id: 'reports',
  routes: [
    { path: 'reports', permission: 'reports:read', page: () => import('./ReportsPage').then((m) => m.ReportsPage) },
    { path: 'reports/daily-flash', permission: 'reports:read', page: () => import('./DailyFlashPage').then((m) => m.DailyFlashPage) },
    { path: 'reports/ap-aging', permission: 'payables:read', page: () => import('./PayablesReportPage').then((m) => m.ApAgingReportPage) },
    { path: 'reports/advances-and-cash', permission: 'payables:read', page: () => import('./PayablesReportPage').then((m) => m.AdvancesAndCashReportPage) },
    { path: 'reports/withholding', permission: 'payables:read', page: () => import('./PayablesReportPage').then((m) => m.WithholdingReportPage) },
  ],
  printRoutes: [
    {
      path: 'reports/statement-of-account/:partyId/print',
      permission: 'reports:read',
      page: () => import('./StatementOfAccountPrintPage').then((m) => m.StatementOfAccountPrintPage),
    },
  ],
  nav: [
    {
      id: 'reports',
      section: 'reports',
      order: 10,
      label: 'reports.nav.reports',
      to: '/app/reports',
      icon: ChartColumn,
      permission: 'reports:read',
      shortcut: 'g r',
      keywords: ['aging', 'statement of account', 'waterfall', 'reconciliation'],
    },
  ],
})
