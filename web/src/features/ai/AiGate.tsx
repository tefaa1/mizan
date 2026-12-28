import { Bot } from 'lucide-react'
import type { ReactNode } from 'react'
import { useContext } from 'react'
import { SessionContext } from '@/features/auth/session'
import { t } from '@/i18n'
import { cn } from '@/lib/utils'
import { useAiInstalled, useAiStatus } from './api'
import type { AiFeatureKey } from './types'

/** Renders its children only when this installation has AI (`app.ai.mode` is not off). Adds no marker itself. */
export function AiGate({ children }: { children: ReactNode }) {
  return useAiInstalled() ? <>{children}</> : null
}

export type AiControlProps = {
  feature: AiFeatureKey
  /** A node, or a function that receives whether the control is blocked by the budget. */
  children: ReactNode | ((state: { disabled: boolean }) => ReactNode)
  className?: string
}

/**
 * Wraps every AI control of a tenant screen (`data-ai-control`): nothing unless the workspace switch and the feature
 * switch are on; disabled with a notice when the month's budget is used up (the manual path is never touched).
 */
export function AiControl({ feature, children, className }: AiControlProps) {
  const status = useAiStatus()
  if (!status || status.mode === 'off' || !status.tenantEnabled || !status.features?.[feature]?.enabled) return null
  const states = [status.budget?.state, status.budget?.useCases[feature]?.state]
  const exhausted = states.includes('EXHAUSTED')
  return (
    <div data-ai-control={feature} className={cn('min-w-0', className)}>
      <fieldset disabled={exhausted} className="contents">
        {typeof children === 'function' ? children({ disabled: exhausted }) : children}
      </fieldset>
      {exhausted || states.includes('WARN') ? (
        <p role="note" className="mt-1 text-xs text-caution" data-testid="ai-budget-notice">
          {t(exhausted ? 'ai.budget.exhausted' : 'ai.budget.warn')}
        </p>
      ) : null}
    </div>
  )
}

/** Installation-level AI UI (`data-ai-admin`): shown whenever the global mode is on, whatever the workspace switch. */
export function AiAdmin({ permission, children, className }: { permission?: string; children: ReactNode; className?: string }) {
  const session = useContext(SessionContext)
  const installed = useAiInstalled()
  if (!installed || (permission && !session?.can(permission))) return null
  return (
    <div data-ai-admin="" className={className}>
      {children}
    </div>
  )
}

/** The label of one answer, exactly as the server words it ("Hand-authored fixture", "Offline baseline", ...). */
export function AiBadge({ badge, provenance, className }: { badge: string | null | undefined; provenance?: string; className?: string }) {
  return (
    <span
      data-testid="ai-badge"
      data-provenance={provenance}
      className={cn('inline-flex items-center gap-1 rounded border border-dashed border-ink-3 px-1.5 py-0.5 text-[11px] text-ink-2', className)}
    >
      <Bot aria-hidden className="size-3" />
      {badge ?? t('ai.badge.none')}
    </span>
  )
}

/** The global badge: "AI: live (claude-opus-5-5)" or "AI: demo replay". Nothing with the mode off. */
export function AiModeBadge({ className }: { className?: string }) {
  const status = useAiStatus()
  if (!status || status.mode === 'off') return null
  return (
    <span
      data-ai-admin=""
      data-testid="ai-mode-badge"
      data-mode={status.mode}
      className={cn('inline-flex items-center gap-1.5 rounded-md border border-dashed border-ink-3 px-2 py-0.5 text-xs text-ink-2', className)}
    >
      <Bot aria-hidden className="size-3.5" />
      {status.mode === 'live' ? t('ai.mode.live', { model: status.model ?? '' }) : t('ai.mode.mock')}
    </span>
  )
}
