import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { useSearchParams } from 'react-router'
import { EmptyState, MoneyCell, PageHeader, ProblemAlert, StatusChip } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { useSession } from '@/features/auth/session'
import { t } from '@/i18n'
import { apiGet, apiPost, apiPut } from '@/lib/api'
import { apiQuery } from '@/lib/query'
import type { components } from '@/api/schema'

type Refund = components['schemas']['RefundDto']

const FIELD = 'rounded border border-line-strong bg-surface px-2 py-1'
const METHODS = ['TRANSFER', 'STORE_CREDIT', 'ORIGINAL_PAYMENT'] as const
const qualify = (value: string) => value.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '')

const refundsQuery = apiQuery<{ items?: Refund[] }>(['refunds', 'list'], '/api/refunds', { query: { size: 200 } })

/** The refund as stored now (its version, lines and dates): the list endpoint answers one refund for `?id=`. */
async function freshRefund(id: string): Promise<Refund> {
  const page = await apiGet<{ items?: Refund[] }>('/api/refunds', { query: { id } })
  const refund = page.items?.[0]
  if (!refund) throw new Error(`Refund ${id} is gone`)
  return refund
}

/** Screen 31 (r2a 8): customer refunds; the accountant sets the method and payee, saves (C2) and submits (C3). */
export function RefundsPage() {
  const session = useSession()
  const client = useQueryClient()
  const [params, setParams] = useSearchParams()
  const query = useQuery(refundsQuery)
  const selected = params.get('refund')
  const rows = query.data?.items ?? []
  const current = rows.find((row) => row.id === selected)
  const [method, setMethod] = useState('')
  const [payeeName, setPayeeName] = useState('')
  const [payeeAccount, setPayeeAccount] = useState('')
  const refresh = () => void client.invalidateQueries({ queryKey: ['refunds'] })
  const save = useMutation({
    mutationFn: async () => {
      const fresh = await freshRefund(current!.id!)
      const body = {
        orderId: fresh.orderId,
        shipmentId: fresh.shipmentId,
        reason: fresh.reason,
        returnedOn: fresh.returnedOn,
        shippingRefundGrossMinor: fresh.shippingRefundGrossMinor,
        lines: fresh.lines ?? [],
        method: method || fresh.method,
        payeeKind: 'BANK_ACCOUNT',
        payeeName,
        payeeAccount: payeeAccount.replace(/\s+/g, ''),
      }
      return apiPut<Refund>(`/api/refunds/${fresh.id}`, body, { ifMatch: fresh.version ?? 0 })
    },
    onSuccess: refresh,
  })
  const submit = useMutation({
    mutationFn: async () => {
      const fresh = await freshRefund(current!.id!)
      return apiPost<Refund>(`/api/refunds/${fresh.id}/transitions`, { to: 'SUBMITTED' }, { ifMatch: fresh.version ?? 0 })
    },
    onSuccess: refresh,
  })
  return (
    <div>
      <PageHeader eyebrow={t('refunds.eyebrow')} title={t('refunds.title')} description={t('refunds.summary')} />
      {query.isPending ? (
        <Skeleton className="h-40 w-full" />
      ) : query.isError ? (
        <ProblemAlert error={query.error} onRetry={() => void query.refetch()} />
      ) : rows.length === 0 ? (
        <EmptyState title={t('refunds.empty')} />
      ) : (
        <div className="panel overflow-x-auto">
          <table className="w-full text-[13px]">
            <thead className="text-xs text-ink-3">
              <tr>
                <th className="px-3 py-2 text-start font-medium">{t('refunds.col.number')}</th>
                <th className="px-3 py-2 text-start font-medium">{t('refunds.col.order')}</th>
                <th className="px-3 py-2 text-start font-medium">{t('refunds.col.method')}</th>
                <th className="px-3 py-2 text-end font-medium">{t('refunds.col.total')}</th>
                <th className="px-3 py-2 text-start font-medium">{t('refunds.col.state')}</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((row) => (
                <tr
                  key={row.id}
                  data-testid={`refund-row-${qualify(row.orderNumber ?? row.number ?? '')}`}
                  className={selected === row.id ? 'cursor-pointer border-t border-line bg-surface-2' : 'cursor-pointer border-t border-line'}
                  onClick={() => {
                    setParams({ refund: row.id ?? '' })
                    setMethod(row.method ?? '')
                  }}
                >
                  <td className="px-3 py-2 font-medium">
                    <button type="button">{row.number}</button>
                  </td>
                  <td className="px-3 py-2">{row.orderNumber}</td>
                  <td className="px-3 py-2">{row.method ?? '—'}</td>
                  <td className="px-3 py-2">
                    <MoneyCell minor={row.totalMinor ?? 0} currency={row.currency ?? 'EGP'} />
                  </td>
                  <td className="px-3 py-2">
                    <StatusChip state={row.state} tone="neutral" label={row.state ?? ''} />
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {current ? (
        <div className="panel mt-3 space-y-2 p-3 text-[13px]">
          <p className="flex items-center gap-2">
            <span className="font-medium">{current.number}</span>
            <StatusChip data-testid="refund-state" state={current.state} tone="neutral" label={current.state ?? ''} />
            {current.payeeLast4 ? <span className="font-mono">···{current.payeeLast4}</span> : null}
          </p>
          {session.can('refunds:request') && current.state === 'REQUESTED' ? (
            <form
              className="flex flex-wrap items-end gap-2"
              onSubmit={(e) => {
                e.preventDefault()
                save.mutate()
              }}
            >
              <label className="flex flex-col text-xs">
                {t('refunds.col.method')}
                <select data-testid="refund-method" className={FIELD} value={method} onChange={(e) => setMethod(e.target.value)}>
                  <option value="">—</option>
                  {METHODS.map((m) => (
                    <option key={m} value={m}>
                      {m}
                    </option>
                  ))}
                </select>
              </label>
              <label className="flex flex-col text-xs">
                {t('refunds.payeeName')}
                <input data-testid="refund-payee-name" className={FIELD} value={payeeName} onChange={(e) => setPayeeName(e.target.value)} />
              </label>
              <label className="flex flex-col text-xs">
                IBAN
                <input data-testid="refund-payee-account" className={FIELD} value={payeeAccount} onChange={(e) => setPayeeAccount(e.target.value)} />
              </label>
              <button type="submit" data-testid="refund-save" className="btn" disabled={save.isPending}>
                {t('refunds.save')}
              </button>
              <button type="button" data-testid="refund-submit" className="btn btn-primary" disabled={submit.isPending} onClick={() => submit.mutate()}>
                {t('refunds.submit')}
              </button>
            </form>
          ) : null}
          {save.isError ? <ProblemAlert error={save.error} /> : null}
          {submit.isError ? <ProblemAlert error={submit.error} /> : null}
        </div>
      ) : null}
    </div>
  )
}
