import type { ReactNode } from 'react'
import { cn } from '@/lib/utils'

export type KeyValueItem = {
  label: string
  value: ReactNode
  /** Right-aligned, tabular (amounts, counts). */
  numeric?: boolean
  /** Mono (codes and ids). */
  mono?: boolean
  /** Hint under the value. */
  hint?: ReactNode
}

export type KeyValueProps = {
  items: readonly KeyValueItem[]
  /** Pairs per row on wide screens. */
  columns?: 1 | 2 | 3
  /** "stacked" (default): label above value. "inline": label and value on one line (side panels). */
  layout?: 'stacked' | 'inline'
  className?: string
}

/** Facts about one record as a description list. Values may be Arabic data: they get dir="auto". */
export function KeyValue({ items, columns = 2, layout = 'stacked', className }: KeyValueProps) {
  if (layout === 'inline') {
    return (
      <dl className={cn('divide-y divide-line text-[13px]', className)}>
        {items.map((item) => (
          <div key={item.label} className="flex items-baseline justify-between gap-4 py-1.5">
            <dt className="shrink-0 text-ink-3">{item.label}</dt>
            <dd dir="auto" className={cn('min-w-0 text-end text-ink', item.numeric && 'tabular-nums', item.mono && 'code-id')}>
              {item.value}
              {item.hint ? <div className="text-xs text-ink-3">{item.hint}</div> : null}
            </dd>
          </div>
        ))}
      </dl>
    )
  }
  return (
    <dl
      className={cn(
        'grid gap-x-6 gap-y-3 text-[13px]',
        columns === 1 && 'grid-cols-1',
        columns === 2 && 'grid-cols-1 sm:grid-cols-2',
        columns === 3 && 'grid-cols-1 sm:grid-cols-2 lg:grid-cols-3',
        className,
      )}
    >
      {items.map((item) => (
        <div key={item.label} className="min-w-0 space-y-0.5">
          <dt className="eyebrow">{item.label}</dt>
          <dd dir="auto" className={cn('text-ink', item.numeric && 'tabular-nums', item.mono && 'code-id')}>
            {item.value}
            {item.hint ? <div className="text-xs text-ink-3">{item.hint}</div> : null}
          </dd>
        </div>
      ))}
    </dl>
  )
}
