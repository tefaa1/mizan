import { RefreshCw } from 'lucide-react'
import { Link } from 'react-router'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { BrandMark } from '@/components/shell/Brand'
import { Button } from '@/components/ui/button'
import { Spinner } from '@/components/ui/spinner'
import { t } from '@/i18n'
import { toProblemError } from '@/lib/api'

/** Centered loading state used while the session or a lazy route loads. */
export function FullPageLoader({ label }: { label?: string }) {
  return (
    <div className="grid min-h-svh place-items-center p-6" aria-busy="true">
      <div className="flex flex-col items-center gap-3 text-sm text-ink-3">
        <BrandMark className="size-9" />
        <span role="status" className="inline-flex items-center gap-2">
          <Spinner className="size-3.5" />
          {label ?? t('shell.loading')}
        </span>
      </div>
    </div>
  )
}

type FullPageErrorProps = {
  error: unknown
  onRetry?: () => void
}

/** Shown when the API cannot be reached before anything else can render (backend down). */
export function FullPageError({ error, onRetry }: FullPageErrorProps) {
  const problem = toProblemError(error)
  const down = problem.isNetworkError || problem.status >= 500
  return (
    <div className="grid min-h-svh place-items-center p-6">
      <div className="panel w-full max-w-md space-y-4 p-6">
        <BrandMark className="size-8" />
        {down ? (
          <div role="alert" className="space-y-1">
            <h1 className="text-base font-semibold text-ink">{t('shell.apiDown.title')}</h1>
            <p className="text-[13px] text-ink-2">{t('shell.apiDown.detail')}</p>
          </div>
        ) : (
          <ProblemAlert error={problem} />
        )}
        <div className="flex flex-wrap justify-end gap-2">
          <Button variant="ghost" asChild>
            <Link to="/dev/skeleton">{t('shell.apiDown.diagnostics')}</Link>
          </Button>
          {onRetry ? (
            <Button onClick={onRetry}>
              <RefreshCw aria-hidden />
              {t('common.retry')}
            </Button>
          ) : null}
        </div>
      </div>
    </div>
  )
}
