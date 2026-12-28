import { FileText, Landmark } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * E-invoices, VAT and WHT returns, tax evidence - lane TAX, docs/spec/r2a.md, r2b.md (screens 33, 34), r2c.md (KSA).
 * The central router and nav read this file: add routes and entries here, never in src/app.
 */
export const feature = defineFeature({
  id: 'tax',
  routes: [
    { path: 'e-invoices', permission: 'tax:read', page: () => import('./EInvoicesPage').then((m) => m.EInvoicesPage) },
    { path: 'e-invoices/tie-out', permission: 'tax:read', page: () => import('./EvidencePages').then((m) => m.TieOutPage) },
    { path: 'e-invoices/coverage', permission: 'tax:read', page: () => import('./EvidencePages').then((m) => m.CoveragePage) },
    { path: 'e-invoices/ksa', permission: 'tax:read', page: () => import('./EvidencePages').then((m) => m.KsaEvidencePage) },
    { path: 'vat-returns', permission: 'tax:read', page: () => import('./VatReturnsPage').then((m) => m.VatReturnsPage) },
    { path: 'vat-returns/:id', permission: 'tax:read', page: () => import('./VatReturnPage').then((m) => m.VatReturnPage), handle: { crumb: (match) => match.params.id ?? '' } },
  ],
  nav: [
    { id: 'e-invoices', section: 'payables', order: 60, label: 'tax.nav.einvoices', to: '/app/e-invoices', icon: FileText, permission: 'tax:read', keywords: ['eta', 'zatca', 'ubl', 'qr', 'coverage', 'tie-out'] },
    { id: 'vat-returns', section: 'close', order: 60, label: 'tax.nav.vatReturns', to: '/app/vat-returns', icon: Landmark, permission: 'tax:read', keywords: ['vat', 'wht', 'tax return'] },
  ],
})
