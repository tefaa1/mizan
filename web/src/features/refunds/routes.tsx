import { Undo2 } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/** Customer refunds - lane COM, docs/spec/r2a.md screen 31. The central router and nav read this file. */
export const feature = defineFeature({
  id: 'refunds',
  routes: [{ path: 'refunds', permission: 'refunds:request', page: () => import('./RefundsPage').then((m) => m.RefundsPage) }],
  nav: [{ id: 'refunds', section: 'commerce', order: 60, label: 'refunds.nav', to: '/app/refunds', icon: Undo2, permission: 'refunds:request', keywords: ['returns', 'customer refund'] }],
})
