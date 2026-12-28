import { useQuery } from '@tanstack/react-query'
import { CircleCheck, Scale, TriangleAlert } from 'lucide-react'
import { Link, useSearchParams } from 'react-router'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { CodeId } from '@/components/kit/CodeId'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { EmptyState } from '@/components/kit/EmptyState'
import { Money, MoneyCell } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { Label } from '@/components/ui/label'
import { Spinner } from '@/components/ui/spinner'
import { t, tOr } from '@/i18n'
import { allMoneyAccountsQuery, journalPath, type ReconciliationBankItemDto, type ReconciliationBookItemDto, reconciliationQuery } from './api'
import { groupBankItems, reconcile } from './reconciliation-model'
import { LINE_STATUS } from './statuses'
import { SELECT_CLASS } from './ui'

/**
 * Screen 13 (PRODUCT 10.4): the bank reconciliation statement of one account as of a date: bank balance, the
 * outstanding items on each side by type, the book balance and the unexplained difference (zero is the close check).
 */
export function ReconciliationPage() {
  const [params, setParams] = useSearchParams()
  const accounts = useQuery(allMoneyAccountsQuery)
  const list = accounts.data ?? []
  const accountId = params.get('account') || list.find((account) => account.kind === 'BANK')?.id || list[0]?.id || ''
  const asOf = params.get('asOf') ?? ''
  const statementQ = useQuery({ ...reconciliationQuery(accountId, asOf), enabled: accountId !== '' })
  const statement = statementQ.data
  const currency = statement?.currency ?? 'EGP'

  const set = (key: string, value: string) => {
    const next = new URLSearchParams(params)
    if (value) next.set(key, value)
    else next.delete(key)
    setParams(next, { replace: true })
  }

  const bankColumns: DataTableColumn<ReconciliationBankItemDto>[] = [
    { id: 'date', header: t('banking.recon.valueDate'), width: 120, cell: (row) => <BusinessDate value={row.valueDate ?? row.bookingDate ?? ''} /> },
    { id: 'narration', header: t('banking.recon.narration'), cell: (row) => <BidiText className="truncate">{row.narration ?? ''}</BidiText> },
    { id: 'reference', header: t('banking.recon.reference'), width: 160, cell: (row) => (row.reference ? <CodeId value={row.reference ?? ""} /> : null) },
    { id: 'state', header: t('banking.recon.state'), width: 130, cell: (row) => <StatusChip {...statusChipProps(LINE_STATUS, row.state ?? '')} /> },
    { id: 'amount', header: t('banking.recon.amount'), numeric: true, width: 160, cell: (row) => <MoneyCell minor={row.amountMinor ?? 0} currency={currency} /> },
  ]

  const bookColumns: DataTableColumn<ReconciliationBookItemDto>[] = [
    { id: 'date', header: t('banking.recon.documentDate'), width: 120, cell: (row) => <BusinessDate value={row.documentDate ?? ''} /> },
    {
      id: 'journal',
      header: t('banking.recon.journal'),
      width: 150,
      cell: (row) =>
        row.journalId ? (
          <Link to={journalPath(row.journalId)} className="text-money underline-offset-2 hover:underline">
            <CodeId value={row.journalNumber ?? row.journalId ?? ""} />
          </Link>
        ) : null,
    },
    { id: 'description', header: t('banking.recon.description'), cell: (row) => <BidiText className="truncate">{row.description ?? ''}</BidiText> },
    { id: 'source', header: t('banking.recon.source'), width: 120, cell: (row) => row.sourceModule ?? '' },
    { id: 'amount', header: t('banking.recon.amount'), numeric: true, width: 160, cell: (row) => <MoneyCell minor={row.amountMinor ?? 0} currency={currency} /> },
  ]

  const check = statement ? reconcile(statement) : null
  const unexplained = statement?.unexplainedDifferenceMinor ?? check?.computedMinor ?? 0

  return (
    <div className="grid gap-5">
      <PageHeader eyebrow={t('banking.workbench.eyebrow')} title={t('banking.reconciliation.title')} description={t('banking.reconciliation.summary')} />

      <div className="flex flex-wrap items-end gap-3">
        <div className="grid gap-1">
          <Label htmlFor="recon-account" className="text-xs text-ink-3">
            {t('banking.workbench.account')}
          </Label>
          <select id="recon-account" className={SELECT_CLASS} value={accountId} data-testid="reconciliation-account" onChange={(event) => set('account', event.target.value)}>
            {list.map((account) => (
              <option key={account.id} value={account.id}>
                {account.code} · {account.name}
              </option>
            ))}
          </select>
        </div>
        <div className="grid gap-1">
          <Label htmlFor="recon-as-of" className="text-xs text-ink-3">
            {t('banking.recon.asOf')}
          </Label>
          <input id="recon-as-of" type="date" className={SELECT_CLASS} value={asOf || statement?.asOf || ''} data-testid="reconciliation-as-of" onChange={(event) => set('asOf', event.target.value)} />
        </div>
      </div>

      {accounts.error ? <ProblemAlert error={accounts.error} onRetry={() => void accounts.refetch()} /> : null}
      {statementQ.error ? <ProblemAlert error={statementQ.error} onRetry={() => void statementQ.refetch()} /> : null}
      {!accountId && !accounts.isPending ? <EmptyState icon={Scale} title={t('banking.recon.noAccount')} description={t('banking.recon.noAccountHint')} /> : null}
      {statementQ.isPending && accountId ? (
        <p className="flex items-center gap-2 text-[13px] text-ink-3">
          <Spinner /> {t('banking.recon.loading')}
        </p>
      ) : null}

      {statement ? (
        <>
          <section className="panel grid gap-1 p-4" aria-labelledby="recon-summary-title" data-testid="reconciliation-summary">
            <div className="mb-2 flex flex-wrap items-center gap-2">
              <h2 id="recon-summary-title" className="text-sm font-semibold">
                {t('banking.recon.summaryTitle', { account: statement.moneyAccountCode ?? '' })}
              </h2>
              <span className="text-[13px] text-ink-3">
                {t('banking.recon.asOfLabel')} <BusinessDate value={statement.asOf ?? ''} format="long" />
              </span>
              {statement.reconciled || unexplained === 0 ? (
                <StatusChip tone="positive" icon={CircleCheck} label={t('banking.recon.reconciled')} state="RECONCILED" data-testid="reconciliation-state" />
              ) : (
                <StatusChip tone="caution" icon={TriangleAlert} label={t('banking.recon.unreconciled')} state="UNEXPLAINED" data-testid="reconciliation-state" />
              )}
              {statement.complete === false ? <span className="text-xs text-caution">{t('banking.recon.incomplete')}</span> : null}
            </div>
            <dl className="grid max-w-xl gap-1 text-[13px]">
              <Row label={t('banking.recon.bankBalance')} minor={statement.bankBalanceMinor ?? 0} currency={currency} testId="reconciliation-bank-balance" />
              <Row label={t('banking.recon.lessBankNotInBook')} minor={-(statement.bankNotInBookMinor ?? 0)} currency={currency} testId="reconciliation-bank-not-in-book" />
              <Row label={t('banking.recon.plusBookNotInBank')} minor={statement.bookNotInBankMinor ?? 0} currency={currency} testId="reconciliation-book-not-in-bank" />
              <Row label={t('banking.recon.adjustedBank')} minor={check?.adjustedBankMinor ?? 0} currency={currency} strong rule />
              <Row label={t('banking.recon.bookBalance')} minor={statement.bookBalanceMinor ?? 0} currency={currency} testId="reconciliation-book-balance" />
              <Row label={t('banking.recon.unexplained')} minor={unexplained} currency={currency} strong rule testId="reconciliation-unexplained" />
            </dl>
            {statement.statementCoveredThrough ? (
              <p className="mt-2 text-xs text-ink-3">
                {t('banking.recon.coveredThrough')} <BusinessDate value={statement.statementCoveredThrough} />
              </p>
            ) : null}
            {check && !check.consistent ? <p className="mt-1 text-xs text-caution">{t('banking.recon.inconsistent')}</p> : null}
          </section>

          <section aria-labelledby="recon-bank-title" className="grid gap-3">
            <h2 id="recon-bank-title" className="text-sm font-semibold">
              {t('banking.recon.bankNotInBook')}
            </h2>
            {(statement.bankNotInBook ?? []).length === 0 ? (
              <p className="text-[13px] text-ink-3">{t('banking.recon.noneOutstanding')}</p>
            ) : (
              groupBankItems(statement.bankNotInBook ?? []).map((group) => (
                <div key={group.type} className="grid gap-1.5" data-testid={`reconciliation-bank-group-${group.type.toLowerCase()}`}>
                  <h3 className="flex items-center justify-between text-[13px] font-medium text-ink-2">
                    <span>{tOr(`banking.recon.reason.${group.type}`, group.type)}</span>
                    <Money minor={group.totalMinor} currency={currency} strong />
                  </h3>
                  <DataTable
                    label={tOr(`banking.recon.reason.${group.type}`, group.type)}
                    columns={bankColumns}
                    rows={group.items}
                    getRowId={(row) => row.bankLineId ?? `${row.valueDate}-${row.amountMinor}`}
                    maxHeight={240}
                  />
                </div>
              ))
            )}
          </section>

          <section aria-labelledby="recon-book-title" className="grid gap-2">
            <h2 id="recon-book-title" className="text-sm font-semibold">
              {t('banking.recon.bookNotInBank')}
            </h2>
            {(statement.bookNotInBank ?? []).length === 0 ? (
              <p className="text-[13px] text-ink-3">{t('banking.recon.noneOutstanding')}</p>
            ) : (
              <DataTable
                label={t('banking.recon.bookNotInBank')}
                columns={bookColumns}
                rows={statement.bookNotInBank ?? []}
                getRowId={(row) => row.postingId ?? `${row.journalId}-${row.amountMinor}`}
                maxHeight={280}
              />
            )}
          </section>
        </>
      ) : null}
    </div>
  )
}

function Row({ label, minor, currency, strong, rule, testId }: { label: string; minor: number; currency: string; strong?: boolean; rule?: boolean; testId?: string }) {
  return (
    <div className={rule ? 'flex justify-between gap-6 border-t border-line-strong pt-1' : 'flex justify-between gap-6'}>
      <dt className={strong ? 'font-medium text-ink' : 'text-ink-2'}>{label}</dt>
      <dd>
        <Money minor={minor} currency={currency} strong={strong} data-testid={testId} />
      </dd>
    </div>
  )
}
