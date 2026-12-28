import { Banknote, ReceiptText, ScrollText, UserRound, Wallet } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Employee and supplier portal (audience portal) - lane PAY, docs/spec/r2a.md 6.4: Q1/Q2 spending and Q5 advance
 * requests. The central router and nav read this file.
 */
export const feature = defineFeature({
  id: 'portal',
  routes: [],
  nav: [],
  portalRoutes: [
    { path: 'spend', permission: 'portal:spend', page: () => import('./PortalSpendPage').then((m) => m.PortalSpendPage) },
    { path: 'profile', page: () => import('./PortalSupplierPages').then((m) => m.PortalProfilePage) },
    { path: 'bills', permission: 'portal:supplier', page: () => import('./PortalSupplierPages').then((m) => m.PortalBillsPage) },
    { path: 'payments', page: () => import('./PortalSupplierPages').then((m) => m.PortalPaymentsPage) },
    { path: 'statement', permission: 'portal:supplier', page: () => import('./PortalSupplierPages').then((m) => m.PortalStatementPage) },
  ],
  portalNav: [
    { id: 'spend', order: 10, label: 'portal.nav.spend', to: '/portal/spend', icon: Wallet, permission: 'portal:spend' },
    { id: 'bills', order: 20, label: 'portal.nav.bills', to: '/portal/bills', icon: ReceiptText, permission: 'portal:supplier' },
    { id: 'payments', order: 30, label: 'portal.nav.payments', to: '/portal/payments', icon: Banknote },
    { id: 'statement', order: 40, label: 'portal.nav.statement', to: '/portal/statement', icon: ScrollText, permission: 'portal:supplier' },
    { id: 'profile', order: 50, label: 'portal.nav.profile', to: '/portal/profile', icon: UserRound },
  ],
})
