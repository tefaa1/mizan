import { FileCog } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Posting rules (ledger lane). Screens: 21 Posting rules.
 * Routes mount under /app; nav entries appear for sessions holding their permission.
 * The central router and nav read this file: add routes and entries here, never in src/app.
 */
export const feature = defineFeature({
  id: 'postingrules',
  routes: [
    { path: 'posting-rules', permission: 'rules:read', page: () => import('./PostingRulesPage').then((m) => m.PostingRulesPage) },
    { path: 'posting-rules/:id/edit', permission: 'rules:read', page: () => import('./RulesetEditPage').then((m) => m.RulesetEditPage), handle: { crumb: 'Edit' } },
  ],
  nav: [
    {
      id: 'posting-rules',
      section: 'ledger',
      order: 40,
      label: 'postingrules.nav.postingRules',
      to: '/app/posting-rules',
      icon: FileCog,
      permission: 'rules:read',
      keywords: ['ruleset', 'events', 'accounting rules'],
    },
  ],
})
