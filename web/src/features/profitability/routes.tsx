import { Package, PieChart } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Profitability (lane PRF, docs/spec/r2c.md 8.3): screen 38 explorer, its order drawer and the landed-cost tab. The
 * central router and nav read this file.
 */
export const feature = defineFeature({
  id: 'profitability',
  routes: [
    { path: 'profitability', permission: 'profitability:read', page: () => import('./ProfitabilityPage').then((m) => m.ProfitabilityPage) },
    {
      path: 'profitability/orders/:orderKey',
      permission: 'profitability:read',
      page: () => import('./ProfitabilityPage').then((m) => m.ProfitabilityPage),
      handle: { crumb: (match) => decodeURIComponent(match.params.orderKey ?? '') },
    },
    { path: 'profitability/landed-costs', permission: 'profitability:read', page: () => import('./LandedCostsPage').then((m) => m.LandedCostsPage) },
  ],
  nav: [
    {
      id: 'profitability',
      section: 'reports',
      order: 30,
      label: 'profitability.nav.explorer',
      to: '/app/profitability',
      icon: PieChart,
      permission: 'profitability:read',
      shortcut: 'g m',
      keywords: ['margin', 'contribution', 'cogs', 'courier', 'cod'],
    },
    {
      id: 'profitability-landed-costs',
      section: 'reports',
      order: 31,
      label: 'profitability.landed.title',
      to: '/app/profitability/landed-costs',
      icon: Package,
      permission: 'profitability:read',
      keywords: ['landed cost', 'freight', 'customs', 'consignment'],
      sidebar: false,
    },
  ],
})
