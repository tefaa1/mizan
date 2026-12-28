import { Users } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Users (platform lane). Screens: 24 Users and role grants.
 * Routes mount under /app; nav entries appear for sessions holding their permission.
 * The central router and nav read this file: add routes and entries here, never in src/app.
 */
export const feature = defineFeature({
  id: 'users',
  routes: [
    { path: 'users', permission: ['admin:users', 'grants:approve'], page: () => import('./UsersPage').then((m) => m.UsersPage) },
  ],
  nav: [
    {
      id: 'users',
      section: 'admin',
      order: 20,
      label: 'users.nav.users',
      to: '/app/users',
      icon: Users,
      permission: ['admin:users', 'grants:approve'],
      keywords: ['roles', 'grants', 'people'],
    },
  ],
})
