import { Info } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Demo layer (platform lane). The header's business date, "Advance N business days" and "Reset demo" controls live in
 * the shell and call this feature's api/hooks; the guide page lists what is simulated and the tour's sample files.
 */
export const feature = defineFeature({
  id: 'demo',
  routes: [{ path: 'demo', page: () => import('./DemoGuidePage').then((m) => m.DemoGuidePage) }],
  nav: [
    {
      id: 'demo-guide',
      section: 'overview',
      order: 90,
      label: 'demo.nav.guide',
      to: '/app/demo',
      icon: Info,
      sidebar: false,
      keywords: ['help', 'tour', 'sample files', 'simulated'],
    },
  ],
})
