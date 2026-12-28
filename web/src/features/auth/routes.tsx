import { defineFeature } from '@/app/feature'

/**
 * Auth (platform lane): the persona picker at /login. The session itself (cookie, CSRF, cross-tab sync) lives in
 * src/lib/api.ts and src/app/session-sync.ts; RequireAuth guards the back office in the central router.
 */
export const feature = defineFeature({
  id: 'auth',
  publicRoutes: [{ path: 'login', page: () => import('./LoginPage').then((m) => m.LoginPage) }],
})
