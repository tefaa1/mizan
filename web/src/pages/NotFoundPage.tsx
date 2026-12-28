import { ArrowLeft, SearchX } from 'lucide-react'
import { Link, useLocation, useNavigate } from 'react-router'
import { EmptyState } from '@/components/kit/EmptyState'
import { Brand } from '@/components/shell/Brand'
import { Button } from '@/components/ui/button'
import { useDocumentTitle } from '@/hooks/use-document-title'
import { t } from '@/i18n'

/**
 * 404. `inShell` renders inside the back-office shell (unknown /app/... path); otherwise it is a full page.
 * `home` is where "Go to the start page" leads.
 */
export function NotFoundPage({ inShell = false, home = '/' }: { inShell?: boolean; home?: string }) {
  useDocumentTitle(t('shell.notFound.title'))
  const { pathname } = useLocation()
  const navigate = useNavigate()
  const content = (
    <div className="w-full max-w-lg" data-testid="not-found">
      <EmptyState
        icon={SearchX}
        title={t('shell.notFound.heading')}
        description={<span className="break-all">{t('shell.notFound.detail', { path: pathname })}</span>}
        action={
          <div className="flex flex-wrap justify-center gap-2">
            <Button variant="outline" onClick={() => void navigate(-1)}>
              <ArrowLeft aria-hidden className="rtl:rotate-180" />
              {t('common.back')}
            </Button>
            <Button asChild>
              <Link to={home}>{t('shell.notFound.home')}</Link>
            </Button>
          </div>
        }
      />
    </div>
  )
  if (inShell) return <div className="flex justify-center pt-10">{content}</div>
  return (
    <div className="flex min-h-svh flex-col items-center justify-center gap-8 bg-canvas p-6">
      <Link to="/" aria-label={t('shell.brand.home')} className="rounded-md">
        <Brand />
      </Link>
      {content}
    </div>
  )
}
