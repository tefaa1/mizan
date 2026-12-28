import { CircleX, RefreshCw, TriangleAlert, WifiOff } from 'lucide-react'
import type { ReactNode } from 'react'
import { Button } from '@/components/ui/button'
import { t } from '@/i18n'
import { type ProblemError, toProblemError } from '@/lib/api'
import { cn } from '@/lib/utils'

export type ProblemAlertProps = {
  /** Anything thrown by the API client (a ProblemError) or by code. */
  error: unknown
  /** Overrides the problem's title ("Could not load the journals"). */
  title?: string
  onRetry?: () => void
  /** Extra actions (a "Reload" link for 412 stale_version). */
  action?: ReactNode
  className?: string
}

/** 4xx that the user can act on read as caution; server and network failures as negative. */
function toneOf(problem: ProblemError): 'caution' | 'negative' {
  if (problem.status === 0 || problem.status === -1 || problem.status >= 500) return 'negative'
  return 'caution'
}

/**
 * An API problem (RFC 9457) in words: title, detail, the stable `code`, field errors and the server's error
 * reference. role="alert", icon plus text, never colour alone.
 */
export function ProblemAlert({ error, title, onRetry, action, className }: ProblemAlertProps) {
  const problem = toProblemError(error)
  const tone = toneOf(problem)
  const network = problem.isNetworkError
  const Icon = network ? WifiOff : tone === 'negative' ? CircleX : TriangleAlert
  const heading = title ?? (network ? t('kit.problem.networkTitle') : problem.title)
  const detail = network ? t('kit.problem.networkDetail') : problem.detail
  return (
    <div
      role="alert"
      data-tone={tone}
      data-code={problem.code}
      className={cn(
        'flex items-start gap-3 rounded-lg border px-3.5 py-3 text-[13px]',
        tone === 'negative' ? 'border-negative-line bg-negative-subtle' : 'border-caution-line bg-caution-subtle',
        className,
      )}
    >
      <Icon aria-hidden className={cn('mt-0.5 size-4 shrink-0', tone === 'negative' ? 'text-negative' : 'text-caution')} />
      <div className="min-w-0 flex-1 space-y-1">
        <p className={cn('font-semibold', tone === 'negative' ? 'text-negative' : 'text-caution')}>{heading}</p>
        {title && !network ? <p className="text-ink">{problem.title}</p> : null}
        {detail ? <p className="text-pretty text-ink-2">{detail}</p> : null}
        {problem.errors.length > 0 ? (
          <ul className="list-disc ps-5 text-ink-2">
            {problem.errors.map((violation) => (
              <li key={`${violation.field}:${violation.message}`}>
                {violation.field ? <span className="code-id">{violation.field}</span> : null}
                {violation.field ? ': ' : null}
                {violation.message}
              </li>
            ))}
          </ul>
        ) : null}
        {problem.code || problem.errorId ? (
          <p className="flex flex-wrap gap-x-3 text-xs text-ink-3">
            {problem.code ? (
              <span>
                {t('kit.problem.code')} <span className="code-id">{problem.code}</span>
              </span>
            ) : null}
            {problem.errorId ? (
              <span>
                {t('kit.problem.reference')} <span className="code-id">{problem.errorId}</span>
              </span>
            ) : null}
          </p>
        ) : null}
        {onRetry || action ? (
          <div className="flex flex-wrap gap-2 pt-1.5">
            {onRetry ? (
              <Button type="button" variant="outline" size="sm" onClick={onRetry}>
                <RefreshCw aria-hidden />
                {t('common.retry')}
              </Button>
            ) : null}
            {action}
          </div>
        ) : null}
      </div>
    </div>
  )
}
