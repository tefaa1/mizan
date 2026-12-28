import { useQuery } from '@tanstack/react-query'
import type { ReactNode } from 'react'
import { Link } from 'react-router'
import { BusinessDate, Money, Num, PageHeader, ProblemAlert } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import type { components } from '@/api/schema'
import { useSession } from '@/features/auth/session'
import { t } from '@/i18n'
import { apiQuery } from '@/lib/query'

type Amount = { count: number; amountMinor: number; status?: string }
/** `tiles` is a JSON node in the generated schema; its members (r2b 6.5 R2) are typed here. */
export type FlashTiles = {
  deliveredCod: { parcels: number; amountMinor: number }
  rto: { parcels: number }
  remittances: { providerCode: string; expectedMinor: number; receivedMinor: number; overdueItems: number }[]
  moneyAccounts: { code: string; name: string; currency: string; balanceMinor: number }[]
  paymentsDue: Amount
  chequesDue: Amount
  approvalsWaiting: Amount
  claimsNearWindow: { count: number; exposureMinor: number }
}
export type DailyFlash = Omit<components['schemas']['DailyFlash'], 'tiles'> & {
  tiles?: FlashTiles
  recipients?: { count: number; includesMe: boolean }
  currency?: string
}

export const dailyFlashQuery = apiQuery<DailyFlash>(['reports', 'daily-flash'], '/api/reports/daily-flash')

function Tile({ id, label, children }: { id: string; label: string; children: ReactNode }) {
  return (
    <section className="panel space-y-1 p-4" data-testid={`flash-tile-${id}`}>
      <h2 className="eyebrow">{label}</h2>
      <div className="text-[13px] text-ink">{children}</div>
    </section>
  )
}

/** Screen 20, daily flash (r2b 8): yesterday's figures, one tile per query of the API. */
export function DailyFlashPage() {
  const query = useQuery(dailyFlashQuery)
  const { can } = useSession()
  const flash = query.data
  const tiles = flash?.tiles
  const ccy = flash?.currency ?? ''
  let body: ReactNode
  if (query.isPending) body = <Skeleton className="h-48 w-full bg-subtle" aria-hidden />
  else if (query.isError || !tiles) body = <ProblemAlert error={query.error} title={t('reports.flash.loadError')} onRetry={() => void query.refetch()} />
  else
    body = (
      <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 xl:grid-cols-4">
        <Tile id="delivered-cod" label={t('reports.flash.deliveredCod')}>
          <Num value={tiles.deliveredCod.parcels} /> · <Money minor={tiles.deliveredCod.amountMinor} currency={ccy} />
        </Tile>
        <Tile id="rto" label={t('reports.flash.rto')}>
          <Num value={tiles.rto.parcels} />
        </Tile>
        <Tile id="payments-due" label={t('reports.flash.paymentsDue')}>
          <Num value={tiles.paymentsDue.count} /> · <Money minor={tiles.paymentsDue.amountMinor} currency={ccy} />
        </Tile>
        <Tile id="cheques-due" label={t('reports.flash.chequesDue')}>
          <Num value={tiles.chequesDue.count} /> · <Money minor={tiles.chequesDue.amountMinor} currency={ccy} />
        </Tile>
        <Tile id="approvals" label={t('reports.flash.approvals')}>
          <Num value={tiles.approvalsWaiting.count} /> · <Money minor={tiles.approvalsWaiting.amountMinor} currency={ccy} />
        </Tile>
        <Tile id="claims" label={t('reports.flash.claims')}>
          <Num value={tiles.claimsNearWindow.count} /> · <Money minor={tiles.claimsNearWindow.exposureMinor} currency={ccy} />
        </Tile>
        <Tile id="remittances" label={t('reports.flash.remittances')}>
          <ul className="space-y-0.5">
            {tiles.remittances.map((r) => (
              <li key={r.providerCode}>
                {r.providerCode}: <Money minor={r.receivedMinor} currency={ccy} /> / <Money minor={r.expectedMinor} currency={ccy} />
                {r.overdueItems > 0 ? ` · ${t('reports.flash.overdue', { count: r.overdueItems })}` : ''}
              </li>
            ))}
          </ul>
        </Tile>
        <Tile id="money-accounts" label={t('reports.flash.moneyAccounts')}>
          <ul className="space-y-0.5">
            {tiles.moneyAccounts.map((m) => (
              <li key={m.code}>
                {m.code}: <Money minor={m.balanceMinor} currency={m.currency} />
              </li>
            ))}
          </ul>
        </Tile>
      </div>
    )
  return (
    <div className="space-y-5" data-testid="reports-daily-flash">
      <PageHeader
        title={t('reports.flash.title')}
        description={t('reports.flash.summary')}
        meta={
          flash?.reportDate ? (
            <span className="text-[13px] text-ink-3">
              {t('reports.flash.figuresOf')} <BusinessDate value={flash.reportDate} />
            </span>
          ) : null
        }
        className="mb-3"
      />
      {body}
      {flash?.recipients ? (
        <p className="text-[13px] text-ink-2" data-testid="flash-recipients" data-count={flash.recipients.count} data-includes-me={String(flash.recipients.includesMe)}>
          {t('reports.flash.recipients', { count: flash.recipients.count })}
          {flash.recipients.includesMe ? ` ${t('reports.flash.includesMe')}` : ''}{' '}
          {can('admin:settings') ? (
            <Link to="/app/settings" className="underline underline-offset-2">
              {t('reports.flash.manage')}
            </Link>
          ) : null}
        </p>
      ) : null}
    </div>
  )
}
