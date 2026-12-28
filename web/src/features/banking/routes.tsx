import { ArrowLeftRight, Landmark, ListChecks } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Banking (banking lane). Screens: 11 Matching workbench, 12 Money accounts, 13 Reconciliation.
 * Routes mount under /app; nav entries appear for sessions holding their permission.
 * The central router and nav read this file: add routes and entries here, never in src/app.
 */
export const feature = defineFeature({
  id: 'banking',
  routes: [
    { path: 'workbench', permission: 'banking:read', page: () => import('./WorkbenchPage').then((m) => m.WorkbenchPage) },
    { path: 'money-accounts', permission: 'banking:read', page: () => import('./MoneyAccountsPage').then((m) => m.MoneyAccountsPage) },
    { path: 'reconciliation', permission: 'banking:read', page: () => import('./ReconciliationPage').then((m) => m.ReconciliationPage) },
  ],
  nav: [
    {
      id: 'workbench',
      section: 'banking',
      order: 10,
      label: 'banking.nav.workbench',
      to: '/app/workbench',
      icon: ArrowLeftRight,
      permission: 'banking:read',
      shortcut: 'g w',
      keywords: ['matching', 'bank lines', 'remittances'],
    },
    {
      id: 'money-accounts',
      section: 'banking',
      order: 20,
      label: 'banking.nav.moneyAccounts',
      to: '/app/money-accounts',
      icon: Landmark,
      permission: 'banking:read',
      keywords: ['banks', 'wallets', 'bank rules'],
    },
    {
      id: 'reconciliation',
      section: 'banking',
      order: 30,
      label: 'banking.nav.reconciliation',
      to: '/app/reconciliation',
      icon: ListChecks,
      permission: 'banking:read',
      keywords: ['bank reconciliation', 'proof of cash'],
    },
  ],
})
