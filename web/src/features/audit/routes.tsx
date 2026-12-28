import { ScrollText } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/** Audit log (platform lane), screen 25. */
export const feature = defineFeature({
  id: 'audit',
  routes: [{ path: 'audit', permission: 'audit:read', page: () => import('./AuditPage').then((m) => m.AuditPage) }],
  nav: [
    {
      id: 'audit',
      section: 'admin',
      order: 30,
      label: 'audit.nav.audit',
      to: '/app/audit',
      icon: ScrollText,
      permission: 'audit:read',
      keywords: ['history', 'trail', 'who changed'],
    },
  ],
})
