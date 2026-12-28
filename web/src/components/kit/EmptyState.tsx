import type { LucideIcon } from 'lucide-react'
import type { ReactNode } from 'react'
import { cn } from '@/lib/utils'

export type EmptyStateProps = {
  icon?: LucideIcon
  title: string
  description?: ReactNode
  /** A button or link that resolves the emptiness ("Upload a statement"). */
  action?: ReactNode
  /** "panel" (default) draws its own hairline frame; "bare" sits inside an existing panel or table. */
  variant?: 'panel' | 'bare'
  className?: string
  children?: ReactNode
}

/** What a screen or table shows when there is nothing to show, and what to do about it. */
export function EmptyState({ icon: Icon, title, description, action, variant = 'panel', className, children }: EmptyStateProps) {
  return (
    <div
      data-slot="empty-state"
      className={cn(
        'flex flex-col items-center gap-2 px-6 py-10 text-center',
        variant === 'panel' && 'panel',
        className,
      )}
    >
      {Icon ? (
        <span className="mb-1 grid size-9 place-items-center rounded-lg border border-line bg-subtle text-ink-2" aria-hidden>
          <Icon className="size-4.5" />
        </span>
      ) : null}
      <p className="text-sm font-semibold text-ink">{title}</p>
      {description ? <div className="max-w-md text-[13px] text-pretty text-ink-3">{description}</div> : null}
      {children}
      {action ? <div className="mt-2 flex flex-wrap justify-center gap-2">{action}</div> : null}
    </div>
  )
}
