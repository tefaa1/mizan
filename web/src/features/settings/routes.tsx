import { Settings } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Settings (platform lane). Screens: 23 Settings.
 * Routes mount under /app; nav entries appear for sessions holding their permission.
 * The central router and nav read this file: add routes and entries here, never in src/app.
 */
export const feature = defineFeature({
  id: 'settings',
  routes: [
    { path: 'settings', permission: 'admin:settings', page: () => import('./SettingsPage').then((m) => m.SettingsPage) },
  ],
  nav: [
    {
      id: 'settings',
      section: 'admin',
      order: 10,
      label: 'settings.nav.settings',
      to: '/app/settings',
      icon: Settings,
      permission: 'admin:settings',
      keywords: ['entity', 'calendar', 'approval matrix'],
    },
  ],
})
