import { defineFeature } from '@/app/feature'

/**
 * Proof (reporting lane): the minimal public Proof page of SPEC 8.1 at /proof, outside the shell and without a session
 * (the live invariants appear when the visitor is signed in). Registered in src/app/features.ts by the integrator.
 */
export const feature = defineFeature({
  id: 'proof',
  publicRoutes: [{ path: 'proof', page: () => import('./ProofPage').then((m) => m.ProofPage) }],
})
