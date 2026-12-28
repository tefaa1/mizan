import { BookOpen, ListTree, Scale } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Ledger (ledger lane). Screens: 17 Chart of accounts, 18 Journals, 18 Journal, 19 Trial balance, 19 GL detail.
 * Routes mount under /app; nav entries appear for sessions holding their permission.
 * The central router and nav read this file: add routes and entries here, never in src/app.
 */
export const feature = defineFeature({
  id: 'ledger',
  routes: [
    { path: 'accounts', permission: 'ledger:read', page: () => import('./AccountsPage').then((m) => m.AccountsPage) },
    { path: 'journals', permission: 'ledger:read', page: () => import('./JournalsPage').then((m) => m.JournalsPage) },
    { path: 'journals/:id', permission: 'ledger:read', page: () => import('./JournalPage').then((m) => m.JournalPage), handle: { crumb: (match) => match.params.id ?? '' } },
    { path: 'trial-balance', permission: 'ledger:read', page: () => import('./TrialBalancePage').then((m) => m.TrialBalancePage) },
    { path: 'trial-balance/:accountId', permission: 'ledger:read', page: () => import('./GlDetailPage').then((m) => m.GlDetailPage), handle: { crumb: 'GL detail' } },
  ],
  nav: [
    {
      id: 'accounts',
      section: 'ledger',
      order: 10,
      label: 'ledger.nav.accounts',
      to: '/app/accounts',
      icon: ListTree,
      permission: 'ledger:read',
      keywords: ['coa', 'gl accounts'],
    },
    {
      id: 'journals',
      section: 'ledger',
      order: 20,
      label: 'ledger.nav.journals',
      to: '/app/journals',
      icon: BookOpen,
      permission: 'ledger:read',
      shortcut: 'g j',
      keywords: ['entries', 'postings', 'general ledger'],
    },
    {
      id: 'trial-balance',
      section: 'ledger',
      order: 30,
      label: 'ledger.nav.trialBalance',
      to: '/app/trial-balance',
      icon: Scale,
      permission: 'ledger:read',
      shortcut: 'g t',
      keywords: ['tb', 'gl detail', 'balances'],
    },
  ],
})
