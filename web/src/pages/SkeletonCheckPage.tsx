import { useQuery } from '@tanstack/react-query'
import { useEffect, useState } from 'react'
import { Link } from 'react-router'
import { StatusChip } from '@/components/kit/StatusChip'
import { Brand } from '@/components/shell/Brand'
import { useDocumentTitle } from '@/hooks/use-document-title'
import { t } from '@/i18n'

type Ping = { service: string; status: string; at: string }
type Tick = { n: number; at: string; receivedAt: string }

/** /dev/skeleton: is the API reachable through the proxy, and does SSE stream unbuffered (5 ticks, 400 ms apart)? */
export function SkeletonCheckPage() {
  useDocumentTitle(t('dev.skeleton.title'))
  const ping = useQuery({
    queryKey: ['meta', 'ping'],
    queryFn: async (): Promise<Ping> => {
      const response = await fetch('/api/meta/ping')
      if (!response.ok) throw new Error(`HTTP ${response.status}`)
      return (await response.json()) as Ping
    },
  })
  const [ticks, setTicks] = useState<Tick[]>([])

  useEffect(() => {
    const source = new EventSource('/api/meta/sse-check')
    source.addEventListener('tick', (event) => {
      const data = JSON.parse((event as MessageEvent<string>).data) as { n: number; at: string }
      setTicks((current) => [...current, { ...data, receivedAt: new Date().toISOString() }])
      if (data.n === 5) source.close()
    })
    source.onerror = () => source.close()
    return () => source.close()
  }, [])

  return (
    <div className="min-h-svh bg-canvas">
      <main className="mx-auto max-w-2xl space-y-6 p-8">
        <Link to="/" aria-label={t('shell.brand.home')} className="inline-flex rounded-md">
          <Brand />
        </Link>
        <section className="panel space-y-4 p-5 text-sm">
          <h1 className="text-base font-semibold text-ink">{t('dev.skeleton.title')}</h1>
          <p data-testid="ping" className="flex items-center gap-2 text-ink-2">
            {t('dev.skeleton.api')}
            {ping.isSuccess ? (
              <StatusChip tone="positive" label={ping.data.status} />
            ) : ping.isError ? (
              <StatusChip tone="negative" label={t('dev.skeleton.down')} />
            ) : (
              <StatusChip tone="progress" label={t('common.loading')} />
            )}
          </p>
          <div className="space-y-1.5">
            <h2 className="eyebrow">{t('dev.skeleton.sse')}</h2>
            <ol data-testid="sse-ticks" className="space-y-1 font-mono text-xs text-ink-2">
              {ticks.map((tick) => (
                <li key={tick.n}>{t('dev.skeleton.tick', { n: tick.n, sent: tick.at, received: tick.receivedAt })}</li>
              ))}
            </ol>
          </div>
        </section>
      </main>
    </div>
  )
}
