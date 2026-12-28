import type { ReactNode } from 'react'
import { cn } from '@/lib/utils'

/** A proposal a validator rejected: struck through, still readable. Say why next to it, never by the line alone. */
export function Rejected({ children, className, ...props }: { children: ReactNode; className?: string; 'data-testid'?: string }) {
  return (
    <del data-rejected="true" data-testid={props['data-testid']} className={cn('text-ink-3 line-through decoration-negative/70', className)}>
      {children}
    </del>
  )
}
