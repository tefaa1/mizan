import { Gauge } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/** Courier scorecard, leakage and balance tie-out (lane REP, docs/spec/r2a.md 8 screen 32). */
export const feature = defineFeature({
  id: 'scorecards',
  routes: [{ path: 'scorecards', permission: 'reports:read', page: () => import('./ScorecardsPage').then((m) => m.ScorecardsPage) }],
  printRoutes: [{ path: 'print/reports/leakage', permission: 'reports:read', page: () => import('./LeakagePrintPage').then((m) => m.LeakagePrintPage) }],
  nav: [
    {
      id: 'scorecards',
      section: 'reports',
      order: 12,
      label: 'scorecards.nav',
      to: '/app/scorecards',
      icon: Gauge,
      permission: 'reports:read',
      keywords: ['courier scorecard', 'leakage', 'balance tie-out', 'RTO'],
    },
  ],
})
