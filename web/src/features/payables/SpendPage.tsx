import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { useSearchParams } from 'react-router'
import { EmptyState, Money, MoneyCell, PageHeader, ProblemAlert, StatusChip } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { useSession } from '@/features/auth/session'
import { t } from '@/i18n'
import { apiGet, apiPost, newIdempotencyKey, useStepUp } from '@/lib/api'
import { apiQuery } from '@/lib/query'
import { qualify, rowsOf } from './api'
import type { components } from '@/api/schema'

type Payment = components['schemas']['PaymentSummary'] & { advanceOpenMinor?: number }
type CashCount = { statementId?: string; number?: string; countedMinor?: number; state?: string; countedOn?: string }
type CashBox = { id: string; code: string; kind: string; name?: string; currency?: string; version?: number; counts?: CashCount[] }

const FIELD = 'rounded border border-line-strong bg-surface px-2 py-1'
const DENOMINATIONS = [200, 100, 50, 20, 10, 5, 1] as const
const TABS = ['advances', 'cash'] as const

const advancesQuery = apiQuery<{ items?: Payment[] }>(['payables', 'spend', 'advances'], '/api/payments', { query: { kind: 'ADVANCE', size: 200 } })
const boxesQuery = apiQuery<{ items?: CashBox[] }>(['payables', 'spend', 'boxes'], '/api/money-accounts', { query: { include: 'counts', size: 200 } })

/** Screen 30 (r2a 8): advances (pay cash, return the remainder) and the cash box (count by denomination). */
export function SpendPage() {
  const [params, setParams] = useSearchParams()
  const tab = params.get('tab') === 'cash' ? 'cash' : 'advances'
  return (
    <div>
      <PageHeader eyebrow={t('payables.eyebrow')} title={t('payables.spend.title')} description={t('payables.spend.summary')} />
      <div className="mb-3 flex gap-2" role="tablist">
        {TABS.map((key) => (
          <button
            key={key}
            type="button"
            role="tab"
            aria-selected={tab === key}
            data-testid={`spend-tab-${key}`}
            className={tab === key ? 'rounded-md border border-money-line bg-money-subtle text-money px-2 py-1 text-xs font-medium' : 'rounded px-2 py-1 text-xs text-ink-3'}
            onClick={() => setParams({ tab: key })}
          >
            {t(`payables.spend.tab.${key}`)}
          </button>
        ))}
      </div>
      {tab === 'advances' ? <Advances /> : <CashTab />}
    </div>
  )
}

function useCashBox() {
  const boxes = useQuery(boxesQuery)
  return { boxes, box: rowsOf(boxes.data).find((b) => b.kind === 'CASH_BOX') }
}

function Advances() {
  const session = useSession()
  const client = useQueryClient()
  const stepUp = useStepUp()
  const query = useQuery(advancesQuery)
  const { box } = useCashBox()
  const [selected, setSelected] = useState<string | null>(null)
  const [returning, setReturning] = useState(false)
  const [amount, setAmount] = useState('')
  const rows = rowsOf(query.data)
  const current = rows.find((row) => row.id === selected)
  const event = useMutation({
    mutationFn: async (body: Record<string, unknown>) => {
      const fresh = await apiGet<Payment>(`/api/payments/${current!.id}`)
      return stepUp(() => apiPost<Payment>(`/api/payments/${current!.id}/events`, { occurredOn: undefined, moneyAccountId: box?.id, ...body }, { ifMatch: fresh.version ?? 0 }))
    },
    onSuccess: () => {
      setReturning(false)
      void client.invalidateQueries({ queryKey: ['payables', 'spend'] })
    },
  })
  if (query.isPending) return <Skeleton className="h-40 w-full" />
  if (query.isError) return <ProblemAlert error={query.error} onRetry={() => void query.refetch()} />
  if (rows.length === 0) return <EmptyState title={t('payables.spend.empty')} />
  const minor = Math.round(Number(amount.replace(/,/g, '')) * 100)
  return (
    <div className="space-y-3">
      <div className="panel overflow-x-auto">
        <table className="w-full text-[13px]">
          <thead className="text-xs text-ink-3">
            <tr>
              <th className="px-3 py-2 text-start font-medium">{t('payables.run.col.payment')}</th>
              <th className="px-3 py-2 text-start font-medium">{t('payables.run.col.payee')}</th>
              <th className="px-3 py-2 text-end font-medium">{t('payables.run.col.amount')}</th>
              <th className="px-3 py-2 text-start font-medium">{t('payables.bills.col.state')}</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((row) => (
              <tr
                key={row.id}
                data-testid={`spend-advance-${qualify(row.number ?? '')}`}
                className={selected === row.id ? 'cursor-pointer border-t border-line bg-subtle' : 'cursor-pointer border-t border-line'}
                onClick={() => setSelected(row.id ?? null)}
              >
                <td className="px-3 py-2 font-medium">
                  <button type="button" onClick={() => setSelected(row.id ?? null)}>
                    {row.number}
                  </button>
                </td>
                <td className="px-3 py-2">{row.partyName}</td>
                <td className="px-3 py-2">
                  <MoneyCell minor={row.amountMinor ?? 0} currency={row.currency ?? 'EGP'} />
                </td>
                <td className="px-3 py-2">
                  <StatusChip state={row.state} tone="neutral" label={row.state ?? ''} />
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {current && session.can('cash:manage') ? (
        <div className="panel flex flex-wrap items-end gap-2 p-3 text-[13px]">
          {current.state === 'APPROVED' ? (
            <button type="button" data-testid="spend-pay-cash" className="btn btn-primary" disabled={event.isPending} onClick={() => event.mutate({ type: 'PAID_CASH' })}>
              {t('payables.spend.payCash')}
            </button>
          ) : null}
          {current.state === 'CLEARED' ? (
            <button type="button" data-testid="spend-return-remainder" className="btn" onClick={() => setReturning(true)}>
              {t('payables.spend.returnRemainder')}
            </button>
          ) : null}
          {returning ? (
            <form
              className="flex items-end gap-2"
              onSubmit={(e) => {
                e.preventDefault()
                event.mutate({ type: 'REMAINDER_RETURNED', amountMinor: minor })
              }}
            >
              <label className="flex flex-col text-xs">
                {t('payables.run.col.amount')}
                <input data-testid="spend-return-amount" inputMode="decimal" className={FIELD} value={amount} onChange={(e) => setAmount(e.target.value)} />
              </label>
              <button type="submit" data-testid="spend-return-submit" className="btn btn-primary" disabled={!(minor > 0) || event.isPending}>
                {t('payables.spend.record')}
              </button>
            </form>
          ) : null}
          {event.isError ? <ProblemAlert error={event.error} /> : null}
        </div>
      ) : null}
    </div>
  )
}

function CashTab() {
  const client = useQueryClient()
  const { boxes, box } = useCashBox()
  const [counting, setCounting] = useState(false)
  const [quantities, setQuantities] = useState<Record<number, string>>({})
  const [submitted, setSubmitted] = useState<string | null>(null)
  const totalMinor = DENOMINATIONS.reduce((sum, value) => sum + value * 100 * (Number(quantities[value] ?? 0) || 0), 0)
  const count = useMutation({
    mutationFn: async () => {
      const clock = await apiGet<{ asOfDate?: string }>('/api/demo/clock').catch(() => null)
      const countedAt = `${clock?.asOfDate ?? new Date().toISOString().slice(0, 10)}T16:00:00+02:00`
      const rows = DENOMINATIONS.filter((value) => Number(quantities[value] ?? 0) > 0).map((value) => `${box!.code},${countedAt},${value * 100},${Number(quantities[value])}`)
      const csv = ['money_account,counted_at,denomination_minor,quantity', ...rows].join('\n') + '\n'
      const form = new FormData()
      form.append('file', new File([csv], `cash-count-${box!.code.toLowerCase()}-${countedAt.slice(0, 10)}.csv`, { type: 'text/csv' }))
      return apiPost<{ file?: { id?: string } }>('/api/import-files', form, { query: { kind: 'CASH_COUNT' }, idempotencyKey: newIdempotencyKey() })
    },
    onSuccess: (data) => {
      setCounting(false)
      setSubmitted(data.file?.id ?? 'sent')
      const poll = (n: number) => {
        void client.invalidateQueries({ queryKey: ['payables', 'spend', 'boxes'] })
        if (n > 0) setTimeout(() => poll(n - 1), 1500)
      }
      poll(10)
    },
  })
  const detail = useQuery({ ...apiQuery<{ cashBalanceMinor?: number }>(['payables', 'spend', 'boxes', box?.id ?? 'none'], `/api/money-accounts/${box?.id}`), enabled: !!box })
  if (boxes.isPending) return <Skeleton className="h-40 w-full" />
  if (boxes.isError) return <ProblemAlert error={boxes.error} onRetry={() => void boxes.refetch()} />
  if (!box) return <EmptyState title={t('payables.spend.noBox')} />
  const latest = (box.counts ?? [])[0]
  return (
    <div className="space-y-3 text-[13px]">
      <div className="panel p-3">
        <p className="font-medium">{box.name ?? box.code}</p>
        <p>
          {t('payables.spend.balance')} <Money minor={detail.data?.cashBalanceMinor ?? 0} currency={box.currency ?? 'EGP'} />
        </p>
        {latest && submitted ? (
          <p className="mt-1">
            {latest.number}: <Money minor={latest.countedMinor ?? 0} currency={box.currency ?? 'EGP'} />{' '}
            <StatusChip data-testid="cash-count-state" state={latest.state} tone="neutral" label={latest.state ?? ''} />
          </p>
        ) : null}
        <button type="button" data-testid="cash-count-new" className="btn mt-2" onClick={() => setCounting(true)}>
          {t('payables.spend.count')}
        </button>
      </div>
      {counting ? (
        <form
          className="panel space-y-2 p-3"
          onSubmit={(e) => {
            e.preventDefault()
            count.mutate()
          }}
        >
          <div className="flex flex-wrap gap-2">
            {DENOMINATIONS.map((value) => (
              <label key={value} className="flex flex-col text-xs">
                {value}
                <input
                  data-testid={`cash-count-denomination-${value}`}
                  inputMode="numeric"
                  className={`${FIELD} w-20`}
                  value={quantities[value] ?? ''}
                  onChange={(e) => setQuantities({ ...quantities, [value]: e.target.value })}
                />
              </label>
            ))}
          </div>
          <p>
            {t('payables.run.total')} <Money data-testid="cash-count-total" minor={totalMinor} currency={box.currency ?? 'EGP'} />
          </p>
          <button type="submit" data-testid="cash-count-submit" className="btn btn-primary" disabled={totalMinor <= 0 || count.isPending}>
            {t('payables.spend.countSubmit')}
          </button>
          {count.isError ? <ProblemAlert error={count.error} /> : null}
        </form>
      ) : null}
    </div>
  )
}
