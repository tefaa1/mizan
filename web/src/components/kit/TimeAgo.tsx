import { useNow } from '@/hooks/use-now'
import { type DateInput, formatDateTime, formatRelative, toDate } from '@/lib/format'
import { cn } from '@/lib/utils'

type TimeAgoProps = {
  value: DateInput | null | undefined
  className?: string
}

/** "3 minutes ago" for real-time events (audit, jobs); the exact time in the entity zone is in the tooltip. */
export function TimeAgo({ value, className }: TimeAgoProps) {
  const now = useNow()
  if (value === null || value === undefined || value === '') return <span className={className}>{'\u2014'}</span>
  const date = toDate(value)
  if (Number.isNaN(date.getTime())) return <span className={className}>{String(value)}</span>
  return (
    <time dateTime={date.toISOString()} title={formatDateTime(value, { seconds: true })} className={cn('whitespace-nowrap tabular-nums', className)}>
      {formatRelative(value, now)}
    </time>
  )
}
