import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { EmptyState, Money, ProblemAlert, StateChip } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { t } from '@/i18n'
import { humanize } from '@/lib/format'
import { apiPost } from '@/lib/api'
import { meQuery, newIdempotencyKey, portalKeys, type SpendRow, spendQuery, submitRequest, toMinor } from './api'

const FIELD = 'rounded border border-line-strong bg-surface px-2 py-1'
const CATEGORIES = ['TRAVEL', 'MARKETING', 'MEALS', 'OFFICE', 'OTHER'] as const
const qualify = (value: string) => value.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '')

type TeamRow = SpendRow & { approvalRequestId?: string; approvalVersion?: number }
type ClaimLine = { amount: string; category: string }

/** Q1 + Q2 + Q5: the employee's open balance, advances and claims, the advance and claim forms, and team decisions. */
export function PortalSpendPage() {
  const me = useQuery(meQuery)
  const spend = useQuery(spendQuery)
  const client = useQueryClient()
  const [form, setForm] = useState<'advance' | 'claim' | null>(null)
  const [amount, setAmount] = useState('')
  const [purpose, setPurpose] = useState('')
  const [neededBy, setNeededBy] = useState('')
  const [intent, setIntent] = useState(newIdempotencyKey)
  const [advanceNumber, setAdvanceNumber] = useState('')
  const [receipts, setReceipts] = useState<File[]>([])
  const [lines, setLines] = useState<ClaimLine[]>([{ amount: '', category: 'TRAVEL' }])
  const currency = me.data?.currency ?? 'EGP'
  const amountMinor = toMinor(amount)
  const valid = amountMinor !== null && purpose.trim().length >= 5
  const refresh = () => void client.invalidateQueries({ queryKey: portalKeys.spend })
  const request = useMutation({
    mutationFn: () => submitRequest({ kind: 'ADVANCE', amountMinor: amountMinor!, currency, purpose: purpose.trim(), ...(neededBy ? { neededBy } : {}) }, intent),
    onSuccess: () => {
      setAmount('')
      setPurpose('')
      setIntent(newIdempotencyKey())
      refresh()
    },
  })
  const advances = (spend.data?.advances ?? []) as unknown as SpendRow[]
  const claim = useMutation({
    mutationFn: () => {
      const advance = advances.find((a) => a.number === advanceNumber)
      const files: Record<string, File> = {}
      const commandLines = lines.map((line, i) => {
        const receipt = receipts[i]
        if (receipt) files[`receipt${i + 1}`] = receipt
        return {
          amountMinor: toMinor(line.amount) ?? 0,
          expenseCategory: line.category,
          description: receipt?.name ?? line.category,
          receiptPart: receipt ? `receipt${i + 1}` : undefined,
        }
      })
      const command = { kind: 'CLAIM', currency, advancePaymentId: advance?.id, description: advance?.purpose ?? 'Expenses', lines: commandLines }
      return submitRequest(command as never, intent, files)
    },
    onSuccess: () => {
      setIntent(newIdempotencyKey())
      setForm(null)
      refresh()
    },
  })
  const decide = useMutation({
    mutationFn: (row: TeamRow) =>
      apiPost(`/api/approval-requests/${row.approvalRequestId}/decisions`, { decision: 'APPROVE' }, { ifMatch: row.approvalVersion ?? 0 }),
    onSuccess: refresh,
  })
  if (me.isPending || spend.isPending) return <Skeleton className="h-40 w-full" />
  if (me.isError) return <ProblemAlert error={me.error} onRetry={() => void me.refetch()} />
  if (spend.isError) return <ProblemAlert error={spend.error} onRetry={() => void spend.refetch()} />
  const claims = (spend.data.claims ?? []) as unknown as SpendRow[]
  const team = (spend.data.team ?? []) as unknown as TeamRow[]
  return (
    <div className="space-y-4">
      <header className="rounded-3xl bg-forest p-5 text-white sm:p-8">
        <h1 className="text-lg font-medium">{t('portal.spend.title', { name: me.data.partyName ?? '' })}</h1>
        <p data-testid="portal-open-balance" className="mt-4 text-sm text-forest-ink">
          {t('portal.spend.balance')}{' '}
          <Money minor={me.data.openBalanceMinor ?? 0} currency={currency} className="block! text-3xl font-semibold tracking-tight text-white [&_span]:text-inherit" />
        </p>
        <div className="mt-6 flex flex-wrap gap-2">
          <button type="button" data-testid="portal-advance-new" className="btn border-brass bg-brass text-forest hover:bg-white!" onClick={() => setForm('advance')}>
            {t('portal.advance.title')}
          </button>
          <button type="button" data-testid="portal-claim-new" className="btn border-forest-line bg-forest-2 text-white hover:border-brass hover:bg-forest-2!" onClick={() => setForm('claim')}>
            {t('portal.claim.title')}
          </button>
        </div>
      </header>

      {form === 'advance' ? (
        <section className="panel p-4" aria-label={t('portal.advance.title')}>
          <h2 className="mb-2 text-base font-semibold">{t('portal.advance.title')}</h2>
          <form
            className="flex flex-wrap items-end gap-2"
            onSubmit={(event) => {
              event.preventDefault()
              if (valid) request.mutate()
            }}
          >
            <label className="flex flex-col text-xs">
              {t('portal.advance.amount', { currency })}
              <input data-testid="portal-advance-amount" inputMode="decimal" className={FIELD} value={amount} onChange={(e) => setAmount(e.target.value)} />
            </label>
            <label className="flex min-w-60 flex-1 flex-col text-xs">
              {t('portal.advance.purpose')}
              <input data-testid="portal-advance-purpose" className={FIELD} maxLength={200} value={purpose} onChange={(e) => setPurpose(e.target.value)} />
            </label>
            <label className="flex flex-col text-xs">
              {t('portal.advance.neededBy')}
              <input data-testid="portal-advance-needed-by" type="date" className={FIELD} value={neededBy} onChange={(e) => setNeededBy(e.target.value)} />
            </label>
            <button type="submit" data-testid="portal-advance-submit" className="btn btn-primary" disabled={!valid || request.isPending}>
              {t('portal.advance.submit')}
            </button>
          </form>
          {request.isError ? <ProblemAlert error={request.error} /> : null}
          {request.data ? (
            <p data-testid="portal-advance-result" className="mt-2 text-sm">
              {t('portal.advance.sent', { number: request.data.number ?? '', state: humanize(request.data.state ?? '').toLowerCase() })}
            </p>
          ) : null}
        </section>
      ) : null}

      {form === 'claim' ? (
        <section className="panel p-4" aria-label={t('portal.claim.title')}>
          <h2 className="mb-2 text-base font-semibold">{t('portal.claim.title')}</h2>
          <form
            className="space-y-2 text-xs"
            onSubmit={(event) => {
              event.preventDefault()
              claim.mutate()
            }}
          >
            <label className="flex flex-col">
              {t('portal.claim.advance')}
              <select data-testid="portal-claim-advance" className={FIELD} value={advanceNumber} onChange={(e) => setAdvanceNumber(e.target.value)}>
                <option value="">—</option>
                {advances
                  .filter((a) => (a.openMinor ?? 0) > 0)
                  .map((a) => (
                    <option key={a.id} value={a.number}>
                      {a.number}
                    </option>
                  ))}
              </select>
            </label>
            <label className="flex flex-col">
              {t('portal.claim.receipts')}
              <input data-testid="portal-receipt-upload" type="file" multiple accept="image/*,application/pdf" onChange={(e) => setReceipts(Array.from(e.target.files ?? []))} />
            </label>
            {lines.map((line, i) => (
              <div key={i} className="flex flex-wrap items-end gap-2">
                <label className="flex flex-col">
                  {t('portal.claim.amount', { n: i + 1 })}
                  <input
                    data-testid={`portal-claim-line-${i + 1}-amount`}
                    inputMode="decimal"
                    className={FIELD}
                    value={line.amount}
                    onChange={(e) => setLines(lines.map((l, j) => (j === i ? { ...l, amount: e.target.value } : l)))}
                  />
                </label>
                <label className="flex flex-col">
                  {t('portal.claim.category')}
                  <select
                    data-testid={`portal-claim-line-${i + 1}-category`}
                    className={FIELD}
                    value={line.category}
                    onChange={(e) => setLines(lines.map((l, j) => (j === i ? { ...l, category: e.target.value } : l)))}
                  >
                    {CATEGORIES.map((c) => (
                      <option key={c} value={c}>
                        {humanize(c)}
                      </option>
                    ))}
                  </select>
                </label>
              </div>
            ))}
            <div className="flex gap-2">
              <button type="button" data-testid="portal-claim-add-line" className="btn" onClick={() => setLines([...lines, { amount: '', category: 'TRAVEL' }])}>
                {t('portal.claim.addLine')}
              </button>
              <button type="submit" data-testid="portal-claim-submit" className="btn btn-primary" disabled={claim.isPending}>
                {t('portal.claim.submit')}
              </button>
            </div>
          </form>
          {claim.isError ? <ProblemAlert error={claim.error} /> : null}
        </section>
      ) : null}

      <SpendList testId="portal-advances" title={t('portal.advances.title')} rows={advances} />
      <SpendList testId="portal-claims" title={t('portal.claims.title')} rows={claims} />
      {me.data.lineManager || team.length > 0 ? (
        <section className="panel p-4" aria-label={t('portal.team.title')} data-testid="portal-team">
          <h2 className="mb-2 text-base font-semibold">{t('portal.team.title')}</h2>
          {team.length === 0 ? (
            <EmptyState title={t('portal.empty')} />
          ) : (
            <ul className="divide-y divide-line">
              {team.map((row) => (
                <li key={row.id} data-testid={`portal-task-${qualify(row.number)}`} className="flex items-center justify-between gap-2 py-2 text-[13px]">
                  <span>
                    <span className="font-medium">{row.number}</span> <span className="text-ink-3">{row.partyName ?? ''}</span>
                  </span>
                  <span className="flex items-center gap-2">
                    <Money minor={row.amountMinor ?? row.totalMinor ?? 0} currency={row.currency} />
                    <button type="button" data-testid={`portal-approve-${qualify(row.number)}`} className="btn btn-primary" disabled={decide.isPending} onClick={() => decide.mutate(row)}>
                      {t('portal.team.approve')}
                    </button>
                  </span>
                </li>
              ))}
            </ul>
          )}
          {decide.isError ? <ProblemAlert error={decide.error} /> : null}
        </section>
      ) : null}
    </div>
  )
}

function SpendList({ testId, title, rows }: { testId: string; title: string; rows: SpendRow[] }) {
  return (
    <section className="panel p-4" aria-label={title} data-testid={testId}>
      <h2 className="mb-2 text-base font-semibold">{title}</h2>
      {rows.length === 0 ? (
        <EmptyState title={t('portal.empty')} />
      ) : (
        <ul className="divide-y divide-line">
          {rows.map((row) => (
            <li key={row.id} data-testid={`${testId}-${row.number}`} className="flex items-center justify-between gap-2 py-2 text-[13px]">
              <span>
                <span className="font-medium">{row.number}</span> <span className="text-ink-3">{row.partyName ?? row.purpose ?? ''}</span>
              </span>
              <span className="flex items-center gap-2">
                <Money minor={row.amountMinor ?? row.totalMinor ?? 0} currency={row.currency} />
                <StateChip state={row.state} />
              </span>
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}
