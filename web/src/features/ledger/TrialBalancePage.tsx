import { useQuery } from '@tanstack/react-query'
import { Scale } from 'lucide-react'
import { useNavigate, useSearchParams } from 'react-router'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { Money, MoneyCell } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { glDetailPath, type TrialBalanceLine, trialBalanceQuery } from '@/features/ledger/api'
import { DateInput, ToolbarField } from '@/features/ledger/controls'
import { BALANCE_STATUS } from '@/features/ledger/statuses'
import { t } from '@/i18n'

/**
 * Screen 19: the trial balance as of a date (default: the business date). Net presentation per account (debit or
 * credit), totals that must be equal, and Enter or a click on an account opens its GL detail up to that date.
 */
export function TrialBalancePage() {
  const navigate = useNavigate()
  const [params, setParams] = useSearchParams()
  const asOf = params.get('asOf') ?? ''
  const includeZero = params.get('includeZero') === 'true'
  const trialBalance = useQuery(trialBalanceQuery({ asOf, includeZero }))
  const data = trialBalance.data
  const currency = data?.currency ?? 'EGP'
  const lines = data?.lines ?? []
  const balanced = data ? (data.balanced ?? data.totalDebitMinor === data.totalCreditMinor) : undefined

  const setParam = (key: string, value: string | null) =>
    setParams(
      (current) => {
        const next = new URLSearchParams(current)
        if (value) next.set(key, value)
        else next.delete(key)
        return next
      },
      { replace: true },
    )

  const columns: DataTableColumn<TrialBalanceLine>[] = [
    { id: 'code', header: t('ledger.trialBalance.col.code'), width: 100, cell: (line) => <span className="code-id">{line.accountCode}</span> },
    {
      id: 'account',
      header: t('ledger.trialBalance.col.account'),
      minWidth: 260,
      cell: (line) => (
        <span className="flex min-w-0 items-baseline gap-2">
          <BidiText className="truncate">{line.nameEn}</BidiText>
          {line.nameAr ? (
            <span lang="ar" dir="auto" className="truncate font-arabic text-ink-3">
              {line.nameAr}
            </span>
          ) : null}
        </span>
      ),
    },
    { id: 'type', header: t('ledger.trialBalance.col.type'), width: 110, cell: (line) => <span className="text-ink-2">{line.type ? t(`ledger.type.${line.type}`) : ''}</span> },
    {
      id: 'debit',
      header: t('ledger.trialBalance.col.debit'),
      numeric: true,
      width: 170,
      cell: (line) => (line.debitMinor ? <MoneyCell minor={line.debitMinor} currency={currency} showCurrency={false} data-testid={`trial-balance-debit-${line.accountCode}`} /> : null),
    },
    {
      id: 'credit',
      header: t('ledger.trialBalance.col.credit'),
      numeric: true,
      width: 170,
      cell: (line) => (line.creditMinor ? <MoneyCell minor={line.creditMinor} currency={currency} showCurrency={false} data-testid={`trial-balance-credit-${line.accountCode}`} /> : null),
    },
  ]

  return (
    <div>
      <PageHeader
        eyebrow={t('ledger.eyebrow')}
        title={t('ledger.trialBalance.title')}
        description={t('ledger.trialBalance.summary')}
        meta={
          data ? (
            <span className="flex flex-wrap items-center gap-2 text-[13px] text-ink-2">
              <StatusChip size="md" {...statusChipProps(BALANCE_STATUS, balanced ? 'BALANCED' : 'UNBALANCED')} data-testid="trial-balance-balanced" />
              {data.asOf ? (
                <span data-testid="trial-balance-as-of">
                  {t('ledger.trialBalance.asOf')} <BusinessDate value={data.asOf} />
                </span>
              ) : null}
            </span>
          ) : null
        }
      />
      <div className="mb-3 flex flex-wrap items-center gap-3">
        <ToolbarField label={t('ledger.trialBalance.asOf')}>
          <DateInput value={asOf} onChange={(event) => setParam('asOf', event.target.value || null)} title={t('ledger.trialBalance.asOfHint')} data-testid="trial-balance-as-of-input" />
        </ToolbarField>
        <label className="flex items-center gap-1.5 text-xs text-ink-2">
          <input
            type="checkbox"
            className="size-3.5 accent-[var(--color-money)]"
            checked={includeZero}
            onChange={(event) => setParam('includeZero', event.target.checked ? 'true' : null)}
            data-testid="trial-balance-include-zero"
          />
          {t('ledger.trialBalance.includeZero')}
        </label>
      </div>
      <DataTable
        data-testid="trial-balance-table"
        label={t('ledger.trialBalance.tableLabel')}
        columns={columns}
        rows={lines}
        getRowId={(line) => line.accountId ?? line.accountCode ?? ''}
        rowTestId={(line) => `trial-balance-row-${line.accountCode}`}
        loading={trialBalance.isPending}
        error={trialBalance.error}
        onRetry={() => void trialBalance.refetch()}
        onRowActivate={(line) => line.accountId && void navigate(glDetailPath(line.accountId, { to: data?.asOf ?? (asOf || null) }))}
        maxHeight="min(70vh, 860px)"
        totals={
          data
            ? {
                account: <span className="font-semibold">{t('ledger.trialBalance.total')}</span>,
                debit: <Money minor={data.totalDebitMinor ?? 0} currency={currency} showCurrency={false} strong data-testid="trial-balance-total-debit" />,
                credit: <Money minor={data.totalCreditMinor ?? 0} currency={currency} showCurrency={false} strong data-testid="trial-balance-total-credit" />,
              }
            : undefined
        }
        empty={{ icon: Scale, title: t('ledger.trialBalance.empty.title'), description: t('ledger.trialBalance.empty.description') }}
      />
    </div>
  )
}
