import type { ComponentProps, ReactNode } from 'react'
import { cn } from '@/lib/utils'

/**
 * Small filter controls for this lane's list screens. A native <select> (not the Radix one) for toolbar filters: it is
 * keyboard-first on every platform, works with the phone's own picker, and needs no portal.
 */
export function NativeSelect({ className, children, ...props }: ComponentProps<'select'>) {
  return (
    <select
      className={cn(
        'h-7 rounded-md border border-input bg-surface ps-2 pe-7 text-xs text-ink outline-none focus-visible:border-ring focus-visible:ring-2 focus-visible:ring-ring/40',
        className,
      )}
      {...props}
    >
      {children}
    </select>
  )
}

/** A labelled toolbar control: the label is visible (WCAG 2.5.3) and tied to the control by nesting. */
export function ToolbarField({ label, children, className }: { label: string; children: ReactNode; className?: string }) {
  return (
    <label className={cn('flex items-center gap-1.5 text-xs text-ink-2', className)}>
      <span className="shrink-0">{label}</span>
      {children}
    </label>
  )
}

export function DateInput({ className, ...props }: Omit<ComponentProps<'input'>, 'type'>) {
  return (
    <input
      type="date"
      className={cn(
        'h-7 rounded-md border border-input bg-surface px-2 text-xs text-ink tabular-nums outline-none focus-visible:border-ring focus-visible:ring-2 focus-visible:ring-ring/40',
        className,
      )}
      {...props}
    />
  )
}
