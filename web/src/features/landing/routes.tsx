import { defineFeature } from '@/app/feature'

/** The public landing page at / (design lane). */
export const feature = defineFeature({
  id: 'landing',
  publicRoutes: [{ index: true, page: () => import('./LandingPage').then((m) => m.LandingPage) }],
})
