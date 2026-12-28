import { CalendarCheck, Repeat } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Month-end close and recurring journals (lane CLS, docs/spec/r2b.md 8, screen 35). Routes mount under /app; the
 * central router and nav read this file.
 */
export const feature = defineFeature({
  id: 'close',
  routes: [
    { path: 'close', permission: 'close:read', page: () => import('./ClosePage').then((m) => m.ClosePage) },
    { path: 'close/:periodId', permission: 'close:read', page: () => import('./ClosePeriodPage').then((m) => m.ClosePeriodPage) },
    { path: 'close/:periodId/late-postings', permission: 'close:read', page: () => import('./LatePostingsPage').then((m) => m.LatePostingsPage) },
    { path: 'recurring-journals', permission: 'close:read', page: () => import('./RecurringJournalsPage').then((m) => m.RecurringJournalsPage) },
  ],
  nav: [
    { id: 'close', section: 'close', order: 10, label: 'close.nav.close', to: '/app/close', icon: CalendarCheck, permission: 'close:read', keywords: ['month end', 'checklist', 'period close'] },
    { id: 'recurring-journals', section: 'close', order: 40, label: 'close.nav.recurring', to: '/app/recurring-journals', icon: Repeat, permission: 'close:read', keywords: ['accruals', 'rent', 'subscriptions'] },
  ],
})
