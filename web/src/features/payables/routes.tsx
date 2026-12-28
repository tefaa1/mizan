import { Banknote, Landmark, ReceiptText, Wallet } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Payables (bills, claims, payment runs, payments) - lane PAY, docs/spec/r2a.md 6.5: B1 bills, B5/B6 payment runs.
 * The central router and nav read this file.
 */
export const feature = defineFeature({
  id: 'payables',
  routes: [
    { path: 'bills', permission: 'payables:read', page: () => import('./BillsPage').then((m) => m.BillsPage) },
    { path: 'payment-runs', permission: 'payables:read', page: () => import('./PaymentRunsPage').then((m) => m.PaymentRunsPage) },
    {
      path: 'payment-runs/:id',
      permission: 'payables:read',
      page: () => import('./PaymentRunPage').then((m) => m.PaymentRunPage),
      handle: { crumb: (match) => match.params.id ?? '' },
    },
    { path: 'spend', permission: 'payables:read', page: () => import('./SpendPage').then((m) => m.SpendPage) },
    { path: 'vendors/bank-changes', permission: 'payables:read', page: () => import('./BankChangesPage').then((m) => m.BankChangesPage) },
  ],
  nav: [
    { id: 'bills', section: 'payables', order: 10, label: 'payables.nav.bills', to: '/app/bills', icon: ReceiptText, permission: 'payables:read', keywords: ['bills', 'claims', 'suppliers'] },
    { id: 'payment-runs', section: 'payables', order: 20, label: 'payables.nav.runs', to: '/app/payment-runs', icon: Banknote, permission: 'payables:read', keywords: ['payments', 'cheques', 'pain.001'] },
    { id: 'spend', section: 'payables', order: 25, label: 'payables.nav.spend', to: '/app/spend', icon: Wallet, permission: 'payables:read', keywords: ['advances', 'cash box', 'count'] },
    { id: 'bank-changes', section: 'payables', order: 30, label: 'payables.nav.bankChanges', to: '/app/vendors/bank-changes', icon: Landmark, permission: 'payables:read', keywords: ['iban', 'vendor', 'call-back'] },
  ],
})
