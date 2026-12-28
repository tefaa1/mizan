import type { LucideIcon } from 'lucide-react'
import type { ComponentProps } from 'react'
import { type StatusTone, TONE_ICONS } from '@/components/kit/status'
import { cn } from '@/lib/utils'

export type { StatusSpec, StatusTone } from '@/components/kit/status'

const TONE_CLASSES: Record<StatusTone, string> = {
  neutral: 'border-line-strong bg-surface text-ink-2',
  info: 'border-line bg-subtle text-ink-2',
  progress: 'border-line-strong bg-subtle text-ink',
  positive: 'border-money-line bg-money-subtle text-money',
  caution: 'border-caution-line bg-caution-subtle text-caution',
  negative: 'border-negative-line bg-negative-subtle text-negative',
}

export type StatusChipProps = {
  tone: StatusTone
  /** The status in words (from t()). Required: a chip is never colour or icon alone. */
  label: string
  /** Replaces the tone's default icon. */
  icon?: LucideIcon
  size?: 'sm' | 'md'
  /** The status code (an API enum such as DOES_NOT_FOOT), rendered as data-state for tests and tours. */
  state?: string
} & Omit<ComponentProps<'span'>, 'children'>

/** A status as icon plus word (tones and vocabularies in `./status`: defineStatuses, statusChipProps). */
export function StatusChip({ tone, label, icon, state, size = 'sm', className, ...props }: StatusChipProps) {
  const Icon = icon ?? TONE_ICONS[tone]
  return (
    <span
      data-tone={tone}
      data-state={state}
      className={cn(
        'inline-flex max-w-full items-center gap-1 rounded-md border font-medium whitespace-nowrap',
        size === 'sm' ? 'h-5 px-1.5 text-[11px]' : 'h-6 px-2 text-xs',
        TONE_CLASSES[tone],
        className,
      )}
      {...props}
    >
      <Icon aria-hidden className={cn('shrink-0', size === 'sm' ? 'size-3' : 'size-3.5')} strokeWidth={2.25} />
      <span className="truncate">{label}</span>
    </span>
  )
}
