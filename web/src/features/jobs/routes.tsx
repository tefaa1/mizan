import { Timer } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/** Background jobs (platform lane): the job queue admin page, reachable from the command palette. */
export const feature = defineFeature({
  id: 'jobs',
  routes: [{ path: 'admin/jobs', permission: 'admin:settings', page: () => import('./JobsPage').then((m) => m.JobsPage) }],
  nav: [
    {
      id: 'jobs',
      section: 'admin',
      order: 90,
      label: 'jobs.nav.jobs',
      to: '/app/admin/jobs',
      icon: Timer,
      permission: 'admin:settings',
      sidebar: false,
      keywords: ['queue', 'outbox', 'dead letters', 'retries'],
    },
  ],
})
