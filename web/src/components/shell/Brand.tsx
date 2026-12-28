import { cn } from '@/lib/utils'

/** The Mizan mark: a balance (ميزان) drawn in white on the money green. Decorative; the wordmark carries the name. */
export function BrandMark({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 32 32" aria-hidden className={cn('size-7 shrink-0', className)}>
      <rect width="32" height="32" rx="6" fill="var(--money)" />
      <g fill="none" stroke="#ffffff" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
        <path d="M16 7v17" />
        <path d="M7.5 11h17" />
        <path d="M11 24h10" />
        <path d="M7.5 11 5 17.5h5z" />
        <path d="M24.5 11 22 17.5h5z" />
      </g>
    </svg>
  )
}

type BrandProps = {
  /** Small line under the wordmark ("COD finance back office"). */
  caption?: string
  /** Show the Arabic name next to the wordmark. */
  arabic?: boolean
  className?: string
}

/** Mark plus wordmark. */
export function Brand({ caption, arabic = true, className }: BrandProps) {
  return (
    <span className={cn('inline-flex items-center gap-2.5', className)}>
      <BrandMark />
      <span className="flex min-w-0 flex-col leading-none">
        <span className="flex items-baseline gap-1.5">
          <span className="text-[15px] font-semibold tracking-tight text-ink">Mizan</span>
          {arabic ? (
            <span lang="ar" className="font-arabic text-[13px] text-ink-3">
              ميزان
            </span>
          ) : null}
        </span>
        {caption ? <span className="mt-1 truncate text-[11px] text-ink-3">{caption}</span> : null}
      </span>
    </span>
  )
}
