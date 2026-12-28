import { ClipboardCheck } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Go-live (ledger lane). Screens: 4 Go-live.
 * Routes mount under /app; nav entries appear for sessions holding their permission.
 * The central router and nav read this file: add routes and entries here, never in src/app.
 */
export const feature = defineFeature({
  id: 'golive',
  routes: [
    { path: 'go-live', permission: 'ledger:read', page: () => import('./GoLivePage').then((m) => m.GoLivePage) },
  ],
  nav: [
    {
      id: 'go-live',
      section: 'onboarding',
      order: 10,
      label: 'golive.nav.goLive',
      to: '/app/go-live',
      icon: ClipboardCheck,
      permission: 'ledger:read',
      keywords: ['opening balances', 'cut-over', 'onboarding'],
    },
  ],
})
