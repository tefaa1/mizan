import { FileOutput } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Exports (reporting lane). Screens: 22 Exports.
 * Routes mount under /app; nav entries appear for sessions holding their permission.
 * The central router and nav read this file: add routes and entries here, never in src/app.
 */
export const feature = defineFeature({
  id: 'exports',
  routes: [
    { path: 'exports', permission: 'exports:run', page: () => import('./ExportsPage').then((m) => m.ExportsPage) },
  ],
  nav: [
    {
      id: 'exports',
      section: 'reports',
      order: 20,
      label: 'exports.nav.exports',
      to: '/app/exports',
      icon: FileOutput,
      permission: 'exports:run',
      keywords: ['journal feed', 'tie-out', 'download'],
    },
  ],
})
