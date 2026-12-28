import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { EmptyState, PageHeader, ProblemAlert, StatusChip } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { useSession } from '@/features/auth/session'
import { t } from '@/i18n'
import { apiGet, apiPost } from '@/lib/api'
import { apiQuery } from '@/lib/query'
import { qualify, rowsOf, type ApprovalRequest } from './api'
import type { components } from '@/api/schema'

type Party = components['schemas']['PartyDetail']
type Account = components['schemas']['BankAccountDto']

const OPEN = new Set(['REQUESTED', 'VERIFIED', 'COOLING_OFF'])
const FIELD = 'rounded border border-line-strong bg-surface px-2 py-1'

const partiesWithAccounts = apiQuery<{ items?: Party[] }>(['payables', 'bank-changes'], '/api/parties', { query: { include: 'bankAccounts', size: 200 } })

/** Vendor bank-detail changes (r2a 4.4 step 4): a call-back on the vendor-master number verifies a requested account. */
export function BankChangesPage() {
  const session = useSession()
  const client = useQueryClient()
  const query = useQuery(partiesWithAccounts)
  const [selected, setSelected] = useState<string | null>(null)
  const [calling, setCalling] = useState(false)
  const [number, setNumber] = useState('')
  const rows = rowsOf(query.data)
    .map((party) => ({ party, account: (party.bankAccounts ?? []).find((a: Account) => OPEN.has(a.state ?? '')) }))
    .filter((row): row is { party: Party; account: Account } => !!row.account)
  const current = rows.find((row) => row.party.id === selected)
  const verify = useMutation({
    mutationFn: async () => {
      const approval = await apiGet<ApprovalRequest>(`/api/approval-requests/${current!.account.approvalRequestId}`)
      return apiPost<ApprovalRequest>(
        `/api/approval-requests/${approval.id}/decisions`,
        { decision: 'APPROVE', evidence: { callBackNumber: number, calledAt: new Date().toISOString() } },
        { ifMatch: approval.version ?? 0 },
      )
    },
    onSuccess: () => {
      setCalling(false)
      void client.invalidateQueries({ queryKey: ['payables', 'bank-changes'] })
    },
  })
  return (
    <div>
      <PageHeader eyebrow={t('payables.eyebrow')} title={t('payables.bankChanges.title')} description={t('payables.bankChanges.summary')} />
      {query.isPending ? (
        <Skeleton className="h-40 w-full" />
      ) : query.isError ? (
        <ProblemAlert error={query.error} onRetry={() => void query.refetch()} />
      ) : rows.length === 0 ? (
        <EmptyState title={t('payables.bankChanges.empty')} />
      ) : (
        <div className="panel overflow-x-auto">
          <table className="w-full text-[13px]">
            <thead className="text-xs text-ink-3">
              <tr>
                <th className="px-3 py-2 text-start font-medium">{t('payables.bills.col.party')}</th>
                <th className="px-3 py-2 text-start font-medium">{t('payables.bankChanges.account')}</th>
                <th className="px-3 py-2 text-start font-medium">{t('payables.bills.col.state')}</th>
              </tr>
            </thead>
            <tbody>
              {rows.map(({ party, account }) => (
                <tr
                  key={party.id}
                  data-testid={`bankchange-row-${qualify(party.code ?? '')}`}
                  className={selected === party.id ? 'cursor-pointer border-t border-line bg-surface-2' : 'cursor-pointer border-t border-line'}
                  onClick={() => {
                    setSelected(party.id ?? null)
                    setNumber(String(((party.settings as Record<string, Record<string, unknown>> | undefined)?.payables?.callbackPhone as string | undefined) ?? party.phone ?? ''))
                  }}
                >
                  <td className="px-3 py-2">
                    <button type="button" className="text-start font-medium" onClick={() => setSelected(party.id ?? null)}>
                      {party.nameEn}
                    </button>
                  </td>
                  <td className="px-3 py-2 font-mono">
                    {account.bankName} ···{account.ibanLast4} {account.coolingOffUntil ? `(${account.coolingOffUntil})` : ''}
                  </td>
                  <td className="px-3 py-2">
                    <StatusChip data-testid={`bankchange-state-${qualify(party.code ?? '')}`} state={account.state} tone="neutral" label={account.state ?? ''} />
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {current && current.account.state === 'REQUESTED' && session.can('bankaccounts:verify') ? (
        <div className="panel mt-3 space-y-2 p-3 text-[13px]">
          <button type="button" data-testid="bankchange-callback" className="btn" onClick={() => setCalling(true)}>
            {t('payables.bankChanges.callback')}
          </button>
          {calling ? (
            <form
              className="flex flex-wrap items-end gap-2"
              onSubmit={(event) => {
                event.preventDefault()
                verify.mutate()
              }}
            >
              <label className="flex flex-col gap-1">
                {t('payables.bankChanges.number')}
                <input className={FIELD} value={number} onChange={(e) => setNumber(e.target.value)} />
              </label>
              <button type="submit" data-testid="bankchange-callback-submit" className="btn btn-primary" disabled={verify.isPending}>
                {t('payables.bankChanges.verify')}
              </button>
            </form>
          ) : null}
          {verify.isError ? <ProblemAlert error={verify.error} /> : null}
        </div>
      ) : null}
    </div>
  )
}
