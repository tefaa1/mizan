import { Landmark } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Financial statements (lane REP, docs/spec/r2b.md 8, screen 36): P&L, balance sheet and cash flow with print views.
 */
export const feature = defineFeature({
  id: 'statements',
  routes: [
    {
      path: 'financial-statements',
      permission: 'reports:read',
      page: () => import('./FinancialStatementsPage').then((m) => m.FinancialStatementsPage),
    },
  ],
  printRoutes: [
    {
      path: 'print/financial-statements/:statement',
      permission: 'reports:read',
      page: () => import('./FinancialStatementPrintPage').then((m) => m.FinancialStatementPrintPage),
    },
  ],
  nav: [
    {
      id: 'financial-statements',
      section: 'reports',
      order: 15,
      label: 'statements.nav',
      to: '/app/financial-statements',
      icon: Landmark,
      permission: 'reports:read',
      keywords: ['profit and loss', 'balance sheet', 'cash flow', 'P&L'],
    },
  ],
})
