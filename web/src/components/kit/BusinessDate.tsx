import type { ComponentProps } from 'react'
import { formatLocalDate, isLocalDate, type LocalDateStyle } from '@/lib/format'
import { cn } from '@/lib/utils'

export type BusinessDateProps = {
  /** A business date as the API sends it: LocalDate "2026-12-02". Never shifted by time zone. */
  value: string | null | undefined
  /** short "2 Dec", medium "2 Dec 2026" (default), weekday "Wed 2 Dec 2026", long "Wednesday 2 December 2026". */
  format?: LocalDateStyle
} & Omit<ComponentProps<'time'>, 'children' | 'dateTime'>

/** A business date (as-of date, document date, due date) as a machine-readable <time>. */
export function BusinessDate({ value, format = 'medium', className, ...props }: BusinessDateProps) {
  if (!value) return <span className={className}>{'\u2014'}</span>
  return (
    <time dateTime={isLocalDate(value) ? value : undefined} className={cn('whitespace-nowrap tabular-nums', className)} {...props}>
      {formatLocalDate(value, format)}
    </time>
  )
}
