import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { EmptyState, Money, ProblemAlert, StatusChip } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { t } from '@/i18n'
import { humanize } from '@/lib/format'
import { apiPost } from '@/lib/api'
import { apiQuery } from '@/lib/query'
import { meQuery, newIdempotencyKey, portalKeys } from './api'

const FIELD = 'rounded border border-line-strong bg-surface px-2 py-1'
const qualify = (value: string) => value.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '')

type Row = Record<string, unknown>
type BankAccount = { id?: string; state?: string; ibanLast4?: string; bankName?: string; coolingOffUntil?: string }

const billsQuery = apiQuery<{ bills?: Row[] }>(['portal', 'bills'], '/api/portal/bills')
const statementQuery = apiQuery<{ statement?: Row[] }>(['portal', 'statement'], '/api/portal/bills', { query: { view: 'statement' } })
const paymentsQuery = apiQuery<{ payments?: Row[] }>(['portal', 'payments'], '/api/portal/payments')

const str = (row: Row | undefined, key: string) => (row?.[key] == null ? '' : String(row[key]))
const num = (row: Row | undefined, key: string) => Number(row?.[key] ?? 0)

/** Q1 profile: the payee's bank accounts and a request for new bank details (Q5 BANK_ACCOUNT, with the bank letter). */
export function PortalProfilePage() {
  const me = useQuery(meQuery)
  const client = useQueryClient()
  const [open, setOpen] = useState(false)
  const [iban, setIban] = useState('')
  const [bank, setBank] = useState('')
  const [letter, setLetter] = useState<File | null>(null)
  const [intent, setIntent] = useState(newIdempotencyKey)
  const request = useMutation({
    mutationFn: () => {
      const form = new FormData()
      const command = { kind: 'BANK_ACCOUNT', bankAccount: { currency: me.data?.currency ?? 'EGP', bankName: bank, iban: iban.replace(/\s+/g, ''), accountHolderName: me.data?.partyName ?? '' } }
      form.append('command', new Blob([JSON.stringify(command)], { type: 'application/json' }))
      if (letter) form.append('letter', letter)
      return apiPost('/api/portal/requests', form, { idempotencyKey: intent })
    },
    onSuccess: () => {
      setOpen(false)
      setIntent(newIdempotencyKey())
      void client.invalidateQueries({ queryKey: portalKeys.me })
    },
  })
  if (me.isPending) return <Skeleton className="h-40 w-full" />
  if (me.isError) return <ProblemAlert error={me.error} onRetry={() => void me.refetch()} />
  const accounts = ((me.data as unknown as { bankAccounts?: BankAccount[]; accounts?: BankAccount[] }).bankAccounts ??
    (me.data as unknown as { accounts?: BankAccount[] }).accounts ??
    []) as BankAccount[]
  const latest = accounts.find((a) => a.state && a.state !== 'ACTIVE' && a.state !== 'RETIRED' && a.state !== 'REJECTED') ?? accounts[0]
  return (
    <div className="space-y-4">
      <h1 className="text-lg font-semibold">{me.data.partyName}</h1>
      <section className="panel p-4" aria-label={t('portal.profile.bank')}>
        <h2 className="eyebrow mb-2">{t('portal.profile.bank')}</h2>
        {latest ? (
          <p data-testid="portal-bank-state" data-state={latest.state} className="text-[13px]">
            {latest.bankName} ···{latest.ibanLast4} — {latest.state}
            {latest.coolingOffUntil ? ` (${latest.coolingOffUntil})` : ''}
          </p>
        ) : (
          <EmptyState title={t('portal.empty')} />
        )}
        <ul className="mt-2 text-xs text-ink-3">
          {accounts.map((a) => (
            <li key={a.id}>
              {a.bankName} ···{a.ibanLast4} {a.state}
            </li>
          ))}
        </ul>
        <button type="button" data-testid="portal-bank-change" className="btn mt-3" onClick={() => setOpen(true)}>
          {t('portal.profile.change')}
        </button>
        {open ? (
          <form
            className="mt-3 flex flex-wrap items-end gap-2 text-xs"
            onSubmit={(event) => {
              event.preventDefault()
              request.mutate()
            }}
          >
            <label className="flex flex-col">
              IBAN
              <input data-testid="portal-bank-change-iban" className={FIELD} value={iban} onChange={(e) => setIban(e.target.value)} />
            </label>
            <label className="flex flex-col">
              {t('portal.profile.bankName')}
              <input data-testid="portal-bank-change-bank" className={FIELD} value={bank} onChange={(e) => setBank(e.target.value)} />
            </label>
            <label className="flex flex-col">
              {t('portal.profile.letter')}
              <input data-testid="portal-bank-change-letter" type="file" accept="application/pdf,image/*" onChange={(e) => setLetter(e.target.files?.[0] ?? null)} />
            </label>
            <button type="submit" data-testid="portal-bank-change-submit" className="btn btn-primary" disabled={!iban || request.isPending}>
              {t('portal.profile.submit')}
            </button>
          </form>
        ) : null}
        {request.isError ? <ProblemAlert error={request.error} /> : null}
      </section>
    </div>
  )
}

/** Q3 the supplier's bills with their portal state. */
export function PortalBillsPage() {
  const query = useQuery(billsQuery)
  if (query.isPending) return <Skeleton className="h-40 w-full" />
  if (query.isError) return <ProblemAlert error={query.error} onRetry={() => void query.refetch()} />
  const rows = query.data.bills ?? []
  return (
    <section className="panel p-4" aria-label={t('portal.bills.title')}>
      <h1 className="eyebrow mb-2">{t('portal.bills.title')}</h1>
      {rows.length === 0 ? (
        <EmptyState title={t('portal.empty')} />
      ) : (
        <ul className="divide-y divide-line text-[13px]">
          {rows.map((row) => {
            const reference = str(row, 'vendorInvoiceNumber') || str(row, 'number')
            return (
              <li key={str(row, 'id')} className="flex items-center justify-between gap-2 py-2">
                <span className="font-medium">{reference}</span>
                <span className="flex items-center gap-2">
                  <Money minor={num(row, 'totalMinor')} currency={str(row, 'currency') || 'EGP'} />
                  <StatusChip data-testid={`portal-bill-state-${qualify(reference)}`} state={str(row, 'portalState')} tone="neutral" label={humanize(str(row, 'portalState'))} />
                </span>
              </li>
            )
          })}
        </ul>
      )}
    </section>
  )
}

/** Q4 payments and the remittance advice of the one opened. */
export function PortalPaymentsPage() {
  const query = useQuery(paymentsQuery)
  const [openId, setOpenId] = useState<string | null>(null)
  if (query.isPending) return <Skeleton className="h-40 w-full" />
  if (query.isError) return <ProblemAlert error={query.error} onRetry={() => void query.refetch()} />
  const rows = query.data.payments ?? []
  const opened = rows.find((row) => str(row, 'id') === openId)
  const advice = (opened?.advice ?? {}) as { lines?: Row[]; totals?: Row }
  const whtCodes = [...new Set((advice.lines ?? []).map((line) => str(line, 'whtTaxCode')).filter(Boolean))]
  return (
    <div className="space-y-4">
      <section className="panel p-4" aria-label={t('portal.payments.title')}>
        <h1 className="eyebrow mb-2">{t('portal.payments.title')}</h1>
        {rows.length === 0 ? (
          <EmptyState title={t('portal.empty')} />
        ) : (
          <ul className="divide-y divide-line text-[13px]">
            {rows.map((row) => (
              <li key={str(row, 'id')}>
                <button
                  type="button"
                  data-testid={`portal-payment-${qualify(str(row, 'number'))}`}
                  className="flex w-full items-center justify-between gap-2 py-2 text-start"
                  onClick={() => setOpenId(str(row, 'id'))}
                >
                  <span className="font-medium">{str(row, 'number')}</span>
                  <span className="flex items-center gap-2">
                    <Money minor={num(row, 'amountMinor')} currency={str(row, 'currency') || 'EGP'} />
                    <StatusChip state={str(row, 'state')} tone="neutral" label={humanize(str(row, 'state'))} />
                  </span>
                </button>
              </li>
            ))}
          </ul>
        )}
      </section>
      {opened ? (
        <section className="panel p-4 text-[13px]" aria-label={t('portal.payments.advice')}>
          <h2 className="eyebrow mb-2">{t('portal.payments.advice')}</h2>
          <ul className="mb-2">
            {(advice.lines ?? []).map((line, i) => (
              <li key={i} className="flex justify-between">
                <span>{str(line, 'reference')}</span>
                <Money minor={num(line, 'netPaidMinor')} currency={str(opened, 'currency') || 'EGP'} />
              </li>
            ))}
          </ul>
          <p data-testid="portal-advice-wht">
            {t('portal.payments.wht')} {whtCodes.join(', ')} <Money minor={num(advice.totals, 'whtMinor')} currency={str(opened, 'currency') || 'EGP'} />
          </p>
        </section>
      ) : null}
    </div>
  )
}

/** Q3 statement of account: movements with the running balance, and the closing balance. */
export function PortalStatementPage() {
  const query = useQuery(statementQuery)
  if (query.isPending) return <Skeleton className="h-40 w-full" />
  if (query.isError) return <ProblemAlert error={query.error} onRetry={() => void query.refetch()} />
  const rows = query.data.statement ?? []
  const closing = rows.length ? num(rows[rows.length - 1], 'balanceMinor') : 0
  return (
    <section className="panel p-4 text-[13px]" aria-label={t('portal.statement.title')}>
      <h1 className="eyebrow mb-2">{t('portal.statement.title')}</h1>
      <table className="w-full">
        <tbody>
          {rows.map((row, i) => (
            <tr key={i} className="border-t border-line">
              <td className="py-1">{str(row, 'date')}</td>
              <td className="py-1">{str(row, 'reference') || str(row, 'rowKind')}</td>
              <td className="py-1 text-end">
                <Money minor={num(row, 'debitMinor') - num(row, 'creditMinor')} currency={str(row, 'currency') || 'EGP'} />
              </td>
              <td className="py-1 text-end">
                <Money minor={num(row, 'balanceMinor')} currency={str(row, 'currency') || 'EGP'} />
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      <p className="mt-2 font-medium">
        {t('portal.statement.closing')} <Money data-testid="portal-statement-closing" minor={closing} currency="EGP" />
      </p>
    </section>
  )
}
