import { ShoppingBag } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Commerce (commerce lane). Screens: 5 Orders, 6 Order money journey.
 * Routes mount under /app; nav entries appear for sessions holding their permission.
 * The central router and nav read this file: add routes and entries here, never in src/app.
 */
export const feature = defineFeature({
  id: 'commerce',
  routes: [
    { path: 'orders', permission: 'commerce:read', page: () => import('./OrdersPage').then((m) => m.OrdersPage) },
    { path: 'orders/:id', permission: 'commerce:read', page: () => import('./OrderPage').then((m) => m.OrderPage), handle: { crumb: (match) => match.params.id ?? '' } },
  ],
  nav: [
    {
      id: 'orders',
      section: 'commerce',
      order: 10,
      label: 'commerce.nav.orders',
      to: '/app/orders',
      icon: ShoppingBag,
      permission: 'commerce:read',
      shortcut: 'g o',
      keywords: ['shipments', 'awb', 'cod'],
    },
  ],
})
