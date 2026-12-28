import { ChevronDown } from 'lucide-react'
import { type ComponentProps, type ReactNode, useId } from 'react'
import { cn } from '@/lib/utils'

/**
 * Small form pieces the intake screens share. A native <select> is used on purpose for the mapper's pickers: it is
 * keyboard-complete (type-ahead, arrows), it works with screen readers without extra roles, and the tour drives it
 * with `selectOption` by value or by the visible label.
 */
export function NativeSelect({ className, children, ...props }: ComponentProps<'select'>) {
  return (
    <span className={cn('relative block min-w-0', className)}>
      <select
        className={cn(
          'h-8 w-full min-w-0 appearance-none truncate rounded-md border border-input bg-surface ps-2.5 pe-8 text-sm text-ink',
          'outline-none focus-visible:border-ring focus-visible:ring-3 focus-visible:ring-ring/50',
          'disabled:cursor-not-allowed disabled:opacity-60 aria-invalid:border-negative',
        )}
        {...props}
      >
        {children}
      </select>
      <ChevronDown aria-hidden className="pointer-events-none absolute end-2 top-1/2 size-4 -translate-y-1/2 text-ink-3" />
    </span>
  )
}

/** A label above a control; `hint` goes under it and is wired with aria-describedby by the caller's id. */
export function Field({
  label,
  hint,
  children,
  className,
  htmlFor,
}: {
  label: ReactNode
  hint?: ReactNode
  children: ReactNode
  className?: string
  htmlFor?: string
}) {
  return (
    <div className={cn('flex min-w-0 flex-col gap-1', className)}>
      <label htmlFor={htmlFor} className="text-xs font-medium text-ink-2">
        {label}
      </label>
      {children}
      {hint ? <p className="text-[11px] text-ink-3">{hint}</p> : null}
    </div>
  )
}

/** A labelled select with its own id (label, select and optional hint). */
export function SelectField({
  label,
  hint,
  className,
  children,
  ...props
}: { label: ReactNode; hint?: ReactNode; className?: string; children: ReactNode } & Omit<ComponentProps<'select'>, 'className'>) {
  const id = useId()
  const hintId = `${id}-hint`
  return (
    <Field label={label} hint={hint ? <span id={hintId}>{hint}</span> : undefined} htmlFor={id} className={className}>
      <NativeSelect id={id} aria-describedby={hint ? hintId : undefined} {...props}>
        {children}
      </NativeSelect>
    </Field>
  )
}

/** A numbered section of a long form panel. */
export function Section({ title, children, className, actions, id }: { title: string; children: ReactNode; className?: string; actions?: ReactNode; id?: string }) {
  const headingId = useId()
  return (
    <section aria-labelledby={headingId} id={id} className={cn('flex flex-col gap-3 border-b border-line px-4 py-4 last:border-b-0', className)}>
      <div className="flex items-center justify-between gap-2">
        <h2 id={headingId} className="text-sm font-semibold text-ink">
          {title}
        </h2>
        {actions}
      </div>
      {children}
    </section>
  )
}
