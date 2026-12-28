import { Wallet } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Treasury (lane TRE, docs/spec/r2c.md 8.1-8.2): screen 37 cash position, 13-week forecast and accuracy. The cockpit's
 * group cash tile is `GroupCashTile` from this folder, mounted by the reporting lane.
 */
export const feature = defineFeature({
  id: 'treasury',
  routes: [
    { path: 'treasury', permission: 'treasury:read', page: () => import('./PositionPage').then((m) => m.PositionPage) },
    { path: 'treasury/forecast', permission: 'treasury:read', page: () => import('./ForecastPage').then((m) => m.ForecastPage) },
    { path: 'treasury/forecast/:runId', permission: 'treasury:read', page: () => import('./ForecastPage').then((m) => m.ForecastPage) },
    { path: 'treasury/accuracy', permission: 'treasury:read', page: () => import('./AccuracyPage').then((m) => m.AccuracyPage) },
  ],
  nav: [
    {
      id: 'treasury',
      section: 'banking',
      order: 40,
      label: 'treasury.nav.cash',
      to: '/app/treasury',
      icon: Wallet,
      permission: 'treasury:read',
      shortcut: 'g f',
      keywords: ['cash', 'forecast', 'treasury', 'group cash'],
    },
  ],
})
