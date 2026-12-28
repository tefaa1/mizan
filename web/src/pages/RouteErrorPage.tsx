import { CircleAlert, RefreshCw } from 'lucide-react'
import { isRouteErrorResponse, Link, useRouteError } from 'react-router'
import { Button } from '@/components/ui/button'
import { useDocumentTitle } from '@/hooks/use-document-title'
import { t } from '@/i18n'
import { NotFoundPage } from '@/pages/NotFoundPage'

/** A lazy chunk that no longer exists on the server: the app was redeployed while this tab was open. */
function isStaleChunkError(error: unknown): boolean {
  return error instanceof Error && /dynamically imported module|Importing a module script failed|Failed to fetch dynamically/i.test(error.message)
}

/**
 * Route errorElement: render crashes, failed lazy imports and 404 responses end up here. With `inShell` the shell
 * stays around the message (errors inside a page); otherwise it is a full page.
 */
export function RouteErrorPage({ inShell = false }: { inShell?: boolean }) {
  const error = useRouteError()
  useDocumentTitle(t('shell.routeError.title'))
  if (isRouteErrorResponse(error) && error.status === 404) return <NotFoundPage inShell={inShell} />

  const stale = isStaleChunkError(error)
  const message = isRouteErrorResponse(error) ? `${error.status} ${error.statusText}` : error instanceof Error ? error.message : String(error)
  return (
    <div className={inShell ? 'flex justify-center pt-10' : 'grid min-h-svh place-items-center bg-canvas p-6'}>
      <div role="alert" className="panel w-full max-w-lg space-y-4 p-6" data-testid="route-error">
        <div className="flex items-start gap-3">
          <CircleAlert className="mt-0.5 size-5 shrink-0 text-negative" aria-hidden />
          <div className="min-w-0 space-y-1">
            <h1 className="font-semibold text-ink">{stale ? t('shell.routeError.staleTitle') : t('shell.routeError.title')}</h1>
            <p className="text-sm text-ink-2">{stale ? t('shell.routeError.staleDetail') : t('shell.routeError.detail')}</p>
            {!stale && import.meta.env.DEV ? (
              <pre className="mt-2 max-h-40 overflow-auto rounded-md border border-line bg-subtle p-2 font-mono text-[11px] whitespace-pre-wrap text-ink-2">{message}</pre>
            ) : null}
          </div>
        </div>
        <div className="flex justify-end gap-2">
          <Button variant="ghost" asChild>
            <Link to="/" reloadDocument>
              {t('shell.routeError.start')}
            </Link>
          </Button>
          <Button onClick={() => window.location.reload()}>
            <RefreshCw aria-hidden />
            {t('shell.routeError.reload')}
          </Button>
        </div>
      </div>
    </div>
  )
}
