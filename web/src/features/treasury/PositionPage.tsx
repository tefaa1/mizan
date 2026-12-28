import { useQuery } from '@tanstack/react-query'
import { EmptyState, Money, MoneyCell, PageHeader, ProblemAlert } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { t } from '@/i18n'
import { cashPositionQuery, shortDate } from './api'
import { GroupCashPanel } from './GroupCashTile'
import { TreasuryTabs } from './TreasuryTabs'

/** Screen 37, Position (r2c 8.2): one row per money account and the group cash panel. */
export function PositionPage() {
  const query = useQuery(cashPositionQuery)
  const data = query.data
  return (
    <div>
      <PageHeader
        eyebrow={t('treasury.eyebrow')}
        title={t('treasury.position.title')}
        description={t('treasury.position.summary')}
        meta={data ? <span data-testid="treasury-currency">{t('treasury.position.currency', { currency: data.currency, date: shortDate(data.asOf) })}</span> : null}
      />
      <TreasuryTabs />
      {query.isPending ? (
        <Skeleton className="h-40 w-full" />
      ) : query.isError ? (
        <ProblemAlert error={query.error} onRetry={() => void query.refetch()} />
      ) : data.accounts.length === 0 ? (
        <EmptyState title={t('treasury.position.empty')} />
      ) : (
        <div className="grid gap-4 xl:grid-cols-[minmax(0,1fr)_20rem]">
          <div tabIndex={0} role="region" aria-label={t('treasury.position.title')} className="panel overflow-x-auto">
            <table data-testid="treasury-cash-table" className="w-full text-[13px]">
              <thead className="text-start text-xs text-ink-3">
                <tr>
                  <th className="px-3 py-2 text-start font-medium">{t('treasury.position.col.account')}</th>
                  <th className="px-3 py-2 text-start font-medium">{t('treasury.position.col.bank')}</th>
                  <th className="px-3 py-2 text-end font-medium">{t('treasury.position.col.book')}</th>
                  <th className="px-3 py-2 text-start font-medium">{t('treasury.position.col.statementEnd')}</th>
                  <th className="px-3 py-2 text-end font-medium">{t('treasury.position.col.closing')}</th>
                  <th className="px-3 py-2 text-end font-medium">{t('treasury.position.col.unmatched')}</th>
                  <th className="px-3 py-2 text-end font-medium">{t('treasury.position.col.difference')}</th>
                </tr>
              </thead>
              <tbody>
                {data.accounts.map((a) => (
                  <tr key={a.moneyAccountId} data-testid={`treasury-cash-row-${a.code}`} className="border-t border-line">
                    <td className="px-3 py-2">
                      <span className="font-medium text-ink">{a.code}</span> <span className="text-ink-3">{a.name}</span>
                    </td>
                    <td className="px-3 py-2 text-ink-2">{a.bankName ?? '—'}</td>
                    <td className="px-3 py-2">
                      <MoneyCell minor={a.bookMinor} currency={a.currency} />
                    </td>
                    <td className="px-3 py-2 text-ink-2">{shortDate(a.bankStatementEnd)}</td>
                    <td className="px-3 py-2">{a.bankClosingMinor !== null ? <MoneyCell minor={a.bankClosingMinor} currency={a.currency} /> : '—'}</td>
                    <td className="px-3 py-2 text-end">
                      {a.unmatchedCount} · <Money minor={a.unmatchedMinor} currency={a.currency} showCurrency={false} />
                    </td>
                    <td className="px-3 py-2">{a.differenceMinor !== null ? <MoneyCell minor={a.differenceMinor} currency={a.currency} /> : '—'}</td>
                  </tr>
                ))}
              </tbody>
              <tfoot>
                <tr className="border-t border-line font-medium">
                  <td className="px-3 py-2" colSpan={2}>
                    {t('treasury.position.total')}
                  </td>
                  <td className="px-3 py-2">
                    <MoneyCell data-testid="treasury-cash-total" minor={data.totalBookMinor} currency={data.currency} strong />
                  </td>
                  <td colSpan={4} />
                </tr>
              </tfoot>
            </table>
          </div>
          <section className="panel self-start p-5" aria-label={t('treasury.group.title')}>
            <h2 className="mb-3 text-lg font-semibold tracking-tight">{t('treasury.group.title')}</h2>
            <GroupCashPanel group={data.group} />
          </section>
        </div>
      )}
    </div>
  )
}
