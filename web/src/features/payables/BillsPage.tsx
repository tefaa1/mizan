import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Drawer, EmptyState, MoneyCell, PageHeader, ProblemAlert, StatusChip } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { useSession } from '@/features/auth/session'
import { t } from '@/i18n'
import { approvalOfQuery, approve, billQuery, billsQuery, qualify, syncReceived, transitionBill } from './api'
import { PayablesTabs } from './PayablesTabs'

const STATES = ['DRAFT', 'SUBMITTED', 'APPROVED', 'SCHEDULED', 'PAID'] as const

/** B1 bills list with state tabs; a row opens the bill (B2) with submit and approve. */
export function BillsPage() {
  const session = useSession()
  const client = useQueryClient()
  const [state, setState] = useState<string | null>(null)
  const [openId, setOpenId] = useState<string | null>(null)
  const [syncing, setSyncing] = useState(false)
  // The sync runs as a job after its 202: the list refreshes for a while so the new drafts appear.
  const query = useQuery({ ...billsQuery(state), refetchInterval: syncing ? 2000 : false })
  const items = query.data?.items ?? []
  const sync = useMutation({
    mutationFn: syncReceived,
    onSuccess: () => {
      setSyncing(true)
      setTimeout(() => {
        setSyncing(false)
        void client.invalidateQueries({ queryKey: ['payables'] })
      }, 30_000)
    },
  })
  return (
    <div>
      <PageHeader
        eyebrow={t('payables.eyebrow')}
        title={t('payables.bills.title')}
        description={t('payables.bills.summary')}
        actions={
          session.can('bills:manage') ? (
            <button type="button" data-testid="bills-sync" className="btn" disabled={sync.isPending} onClick={() => sync.mutate()}>
              {t('payables.bills.sync')}
            </button>
          ) : null
        }
      />
      <PayablesTabs />
      {sync.isError ? <ProblemAlert error={sync.error} /> : null}
      <div className="mb-3 flex flex-wrap gap-2" role="tablist">
        {[null, ...STATES].map((s) => (
          <button
            key={s ?? 'all'}
            type="button"
            role="tab"
            aria-selected={state === s}
            data-testid={`bills-state-${s ?? 'ALL'}`}
            className={state === s ? 'rounded-md border border-money-line bg-money-subtle text-money px-2 py-1 text-xs font-medium' : 'rounded px-2 py-1 text-xs text-ink-3'}
            onClick={() => setState(s)}
          >
            {s ?? t('payables.bills.all')}
          </button>
        ))}
      </div>
      {query.isPending ? (
        <Skeleton className="h-40 w-full" />
      ) : query.isError ? (
        <ProblemAlert error={query.error} onRetry={() => void query.refetch()} />
      ) : items.length === 0 ? (
        <EmptyState title={t('payables.bills.empty')} />
      ) : (
        <div className="panel overflow-x-auto">
          <table data-testid="bills-table" className="w-full text-[13px]">
            <thead className="text-xs text-ink-3">
              <tr>
                <th className="px-3 py-2 text-start font-medium">{t('payables.bills.col.number')}</th>
                <th className="px-3 py-2 text-start font-medium">{t('payables.bills.col.party')}</th>
                <th className="px-3 py-2 text-start font-medium">{t('payables.bills.col.invoice')}</th>
                <th className="px-3 py-2 text-start font-medium">{t('payables.bills.col.due')}</th>
                <th className="px-3 py-2 text-end font-medium">{t('payables.bills.col.total')}</th>
                <th className="px-3 py-2 text-end font-medium">{t('payables.bills.col.open')}</th>
                <th className="px-3 py-2 text-start font-medium">{t('payables.bills.col.state')}</th>
              </tr>
            </thead>
            <tbody>
              {items.map((b) => (
                <tr
                  key={b.id}
                  data-testid={`bill-row-${qualify(b.vendorInvoiceNumber ?? b.number ?? '')}`}
                  className="cursor-pointer border-t border-line hover:bg-subtle"
                  onClick={() => setOpenId(b.id ?? null)}
                >
                  <td className="px-3 py-2 font-medium text-ink" data-testid={`bills-row-${b.number}`}>
                    <button type="button" className="text-start" onClick={() => setOpenId(b.id ?? null)}>
                      {b.number}
                    </button>
                  </td>
                  <td className="px-3 py-2">{b.partyName ?? '—'}</td>
                  <td className="px-3 py-2 text-ink-2">{b.vendorInvoiceNumber ?? '—'}</td>
                  <td className="px-3 py-2 text-ink-2">{b.dueDate}</td>
                  <td className="px-3 py-2">
                    <MoneyCell minor={b.totalMinor ?? 0} currency={b.currency ?? 'EGP'} />
                  </td>
                  <td className="px-3 py-2">
                    <MoneyCell minor={b.openMinor ?? 0} currency={b.currency ?? 'EGP'} />
                  </td>
                  <td className="px-3 py-2">
                    <StatusChip data-testid={`bills-state-chip-${b.number}`} state={b.state} tone={b.onHold ? 'caution' : 'neutral'} label={b.onHold ? `${b.state} · ${t('payables.bills.onHold')}` : (b.state ?? '')} />
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {openId ? <BillDrawer id={openId} onClose={() => setOpenId(null)} /> : null}
    </div>
  )
}

/** B2 one bill: state, evidence, coded lines; submit (preparer) and approve (the approval's next decider). */
function BillDrawer({ id, onClose }: { id: string; onClose: () => void }) {
  const client = useQueryClient()
  const query = useQuery(billQuery(id))
  const bill = query.data
  const approval = useQuery(approvalOfQuery(bill?.state === 'SUBMITTED' ? bill.approvalRequestId : undefined))
  const refresh = () => client.invalidateQueries({ queryKey: ['payables'] })
  const submit = useMutation({ mutationFn: () => transitionBill(bill!, 'SUBMITTED'), onSuccess: refresh })
  const decide = useMutation({ mutationFn: () => approve(approval.data!), onSuccess: refresh })
  const pending = approval.data?.state === 'PENDING'
  return (
    <Drawer open onOpenChange={(open) => (open ? undefined : onClose())} title={bill?.vendorInvoiceNumber ?? bill?.number ?? ''} eyebrow={bill?.number} size="lg">
      {query.isPending ? (
        <Skeleton className="h-40 w-full" />
      ) : query.isError ? (
        <ProblemAlert error={query.error} />
      ) : (
        <div className="space-y-3 text-[13px]">
          <div className="flex flex-wrap items-center gap-2">
            <StatusChip data-testid="bill-state" state={bill?.state} tone="neutral" label={bill?.state ?? ''} />
            <StatusChip data-testid="bill-evidence-status" state={bill?.evidenceStatus} tone="neutral" label={bill?.evidenceStatus ?? '—'} />
            <span className="text-ink-2">{bill?.partyName}</span>
          </div>
          <table className="w-full">
            <thead className="text-xs text-ink-3">
              <tr>
                <th className="py-1 text-start font-medium">#</th>
                <th className="py-1 text-start font-medium">{t('payables.bill.col.description')}</th>
                <th className="py-1 text-start font-medium">{t('payables.bill.col.account')}</th>
                <th className="py-1 text-end font-medium">{t('payables.bill.col.net')}</th>
                <th className="py-1 text-end font-medium">{t('payables.bill.col.vat')}</th>
              </tr>
            </thead>
            <tbody>
              {(bill?.lines ?? []).map((line) => (
                <tr key={line.id ?? line.lineNo} className="border-t border-line">
                  <td className="py-1">{line.lineNo}</td>
                  <td className="py-1">{line.description}</td>
                  <td className="py-1 font-mono" data-testid={`bill-line-account-${line.lineNo}`}>
                    {line.accountCode ?? '—'}
                  </td>
                  <td className="py-1">
                    <MoneyCell minor={line.netMinor ?? 0} currency={bill?.currency ?? 'EGP'} />
                  </td>
                  <td className="py-1">
                    <MoneyCell minor={line.vatMinor ?? 0} currency={bill?.currency ?? 'EGP'} />
                  </td>
                </tr>
              ))}
            </tbody>
            <tfoot>
              <tr className="border-t border-line font-medium">
                <td colSpan={3} className="py-1">
                  {t('payables.run.total')}
                </td>
                <td colSpan={2} className="py-1">
                  <MoneyCell minor={bill?.totalMinor ?? 0} currency={bill?.currency ?? 'EGP'} strong />
                </td>
              </tr>
            </tfoot>
          </table>
          {submit.isError ? <ProblemAlert error={submit.error} /> : null}
          {decide.isError ? (
            <div data-testid="bill-decision-problem">
              <ProblemAlert error={decide.error} />
            </div>
          ) : null}
          <div className="flex gap-2">
            {bill?.state === 'DRAFT' ? (
              <button type="button" data-testid="bill-submit" className="btn btn-primary" disabled={submit.isPending} onClick={() => submit.mutate()}>
                {t('payables.bill.submit')}
              </button>
            ) : null}
            {bill?.state === 'SUBMITTED' ? (
              <button
                type="button"
                data-testid="bill-approve"
                className="btn btn-primary"
                disabled={!pending || !approval.data?.decidableByMe || decide.isPending}
                onClick={() => decide.mutate()}
              >
                {t('payables.bill.approve')}
              </button>
            ) : null}
          </div>
        </div>
      )}
    </Drawer>
  )
}


