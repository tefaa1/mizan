import { FileUp } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Statement intake (intake lane). Screens: 7 Imports, 8 Template mapper, 9 Statement.
 * Routes mount under /app; nav entries appear for sessions holding their permission.
 * The central router and nav read this file: add routes and entries here, never in src/app.
 */
export const feature = defineFeature({
  id: 'intake',
  routes: [
    { path: 'imports', permission: 'intake:read', page: () => import('./ImportsPage').then((m) => m.ImportsPage) },
    { path: 'imports/:id/map', permission: 'intake:read', page: () => import('./MapperPage').then((m) => m.MapperPage), handle: { crumb: (match) => match.params.id ?? '' } },
    { path: 'statements/:id', permission: 'intake:read', page: () => import('./StatementPage').then((m) => m.StatementPage), handle: { crumb: (match) => match.params.id ?? '' } },
  ],
  nav: [
    {
      id: 'imports',
      section: 'statements',
      order: 10,
      label: 'intake.nav.imports',
      to: '/app/imports',
      icon: FileUp,
      permission: 'intake:read',
      shortcut: 'g i',
      keywords: ['upload', 'statements', 'bank file', 'courier'],
    },
  ],
})
