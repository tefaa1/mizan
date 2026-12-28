import { Hammer } from 'lucide-react'
import type { ReactNode } from 'react'
import { EmptyState } from '@/components/kit/EmptyState'
import { PageHeader } from '@/components/kit/PageHeader'
import { t } from '@/i18n'

export type PlaceholderScreenProps = {
  /** Screen number in PRODUCT 10.4 (2..26 for R1). */
  screen: number
  title: string
  /** One sentence: what the screen will do. */
  summary: string
  eyebrow?: string
  /** Release that builds the screen (default R1). */
  release?: string
  children?: ReactNode
}

/**
 * Stand-in for a screen whose feature has not landed yet. It is wired like the real page (route, permission, nav,
 * document title), so the lane that builds the screen replaces this component and nothing else.
 */
export function PlaceholderScreen({ screen, title, summary, eyebrow, release = 'R1', children }: PlaceholderScreenProps) {
  return (
    <div data-testid="placeholder-screen" data-screen={screen}>
      <PageHeader title={title} eyebrow={eyebrow ?? t('kit.placeholder.eyebrow', { screen })} description={summary} />
      <EmptyState
        icon={Hammer}
        title={t('kit.placeholder.title', { release })}
        description={t('kit.placeholder.description', { release })}
      >
        {children}
      </EmptyState>
    </div>
  )
}
