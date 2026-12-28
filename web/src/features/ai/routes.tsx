import { Bot } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/** The optional AI layer (lane AI, docs/spec/r3.md 3.12): screen 43. Hidden while the global mode is off. */
export const feature = defineFeature({
  id: 'ai',
  routes: [{ path: 'ai', permission: 'ai:read', page: () => import('./AiPage').then((m) => m.AiPage) }],
  nav: [
    {
      id: 'ai',
      section: 'admin',
      order: 15,
      label: 'ai.nav.ai',
      to: '/app/ai',
      icon: Bot,
      permission: 'ai:read',
      aiOnly: true,
      keywords: ['ai', 'usage', 'traces', 'budget'],
    },
  ],
})
