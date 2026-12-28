import { ChevronDown } from 'lucide-react'
import type { ComponentProps } from 'react'
import { cn } from '@/lib/utils'

/**
 * A styled native <select> for short pick lists (period, export target, courier). Native on purpose: keyboard and
 * screen-reader behaviour come from the platform, it works on a phone, and the tours drive it with selectOption().
 * (The kit has only the Radix select; reported to the design lane as a candidate for the kit.)
 */
export function NativeSelect({ className, wrapperClassName, ...props }: ComponentProps<'select'> & { wrapperClassName?: string }) {
  return (
    <span className={cn('relative inline-flex min-w-0', wrapperClassName)}>
      <select
        className={cn(
          'h-8 w-full min-w-0 cursor-pointer appearance-none rounded-lg border border-line-strong bg-surface ps-2.5 pe-8 text-[13px] text-ink outline-none',
          'focus-visible:border-ring focus-visible:ring-2 focus-visible:ring-ring/40 disabled:cursor-not-allowed disabled:opacity-50',
          className,
        )}
        {...props}
      />
      <ChevronDown aria-hidden className="pointer-events-none absolute end-2 top-1/2 size-4 -translate-y-1/2 text-ink-3" />
    </span>
  )
}
