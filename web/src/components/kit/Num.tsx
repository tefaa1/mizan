import type { ComponentProps } from 'react'
import { formatNumber } from '@/lib/format'
import { cn } from '@/lib/utils'

type NumProps = {
  value: number | bigint | null | undefined
  maximumFractionDigits?: number
} & Omit<ComponentProps<'span'>, 'children'>

/** A count or quantity with grouping and tabular figures ("1,250"). Money uses <Money>, never this. */
export function Num({ value, maximumFractionDigits, className, ...props }: NumProps) {
  return (
    <span className={cn('tabular-nums', className)} {...props}>
      {value === null || value === undefined ? '\u2014' : formatNumber(value, { maximumFractionDigits })}
    </span>
  )
}
