import { useQuery } from '@tanstack/react-query'
import { Download, FileText, Printer } from 'lucide-react'
import { type FormEvent, useId, useMemo, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import {
  BidiText,
  BusinessDate,
  CodeId,
  DataTable,
  type DataTableColumn,
  EmptyState,
  KeyValue,
  Money,
  MoneyCell,
  ProblemAlert,
} from '@/components/kit'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Skeleton } from '@/components/ui/skeleton'
import { useSession } from '@/features/auth/session'
import { providersQuery, statementOfAccountQuery } from '@/features/reports/api'
import type { StatementOfAccount, StatementOfAccountLine } from '@/features/reports/api-types'
import { bucketLabel } from '@/features/reports/aging'
import { downloadText } from '@/features/reports/csv'
import { statementPrintHref } from '@/features/reports/links'
import { NativeSelect } from '@/features/reports/NativeSelect'
import { rangeLabel } from '@/features/reports/period'
import { documentTypeLabel, partyName, statementCsv, statementFileName, statementTotals } from '@/features/reports/soa'
import { t } from '@/i18n'
import { isLocalDate } from '@/lib/format'

type LineRow = StatementOfAccountLine & { index: number }

/**
 * Statement of account per courier (`GET /api/reports/statement-of-account`): opening balance, movements, running
 * balance, closing balance; a bilingual print view and a CSV built from the same answer.
 */
export function StatementOfAccountReport() {
  const headingId = useId()
  const { can } = useSession()
  const [params, setParams] = useSearchParams()
  const partyId = params.get('partyId') || ''
  const from = isLocalDate(params.get('from')) ? params.get('from') : null
  const to = isLocalDate(params.get('to')) ? params.get('to') : null
  const [draft, setDraft] = useState({ from: from ?? '', to: to ?? '' })

  const providers = useQuery({ ...providersQuery, enabled: can('settlement:read') })
  const statement = useQuery({ ...statementOfAccountQuery(partyId, from, to), enabled: partyId !== '' })

  function update(next: Record<string, string | null>) {
    setParams(
      (current) => {
        const search = new URLSearchParams(current)
        for (const [key, value] of Object.entries(next)) {
          if (value) search.set(key, value)
          else search.delete(key)
        }
        return search
      },
      { replace: true },
    )
  }

  function apply(event: FormEvent) {
    event.preventDefault()
    update({ from: isLocalDate(draft.from) ? draft.from : null, to: isLocalDate(draft.to) ? draft.to : null })
  }

  const providerList = providers.data ?? []
  const knownParty = partyId === '' || providerList.some((provider) => provider.id === partyId)

  return (
    <section aria-labelledby={headingId} data-testid="reports-soa" className="space-y-3">
      <div className="space-y-0.5">
        <h2 id={headingId} className="text-sm font-semibold text-ink">
          {t('reports.soa.heading')}
        </h2>
        <p className="max-w-2xl text-[13px] text-pretty text-ink-3">{t('reports.soa.summary')}</p>
      </div>

      <form onSubmit={apply} className="flex flex-wrap items-end gap-3">
        <label className="flex flex-col gap-1 text-[13px] text-ink-2">
          {t('reports.soa.provider')}
          <NativeSelect
            data-testid="reports-soa-provider"
            value={partyId}
            onChange={(event) => update({ partyId: event.target.value || null })}
            wrapperClassName="w-60"
          >
            <option value="">{t('reports.soa.providerPlaceholder')}</option>
            {!knownParty ? <option value={partyId}>{partyId}</option> : null}
            {providerList.map((provider) => (
              <option key={provider.id} value={provider.id}>
                {provider.nameEn ? `${provider.code} · ${provider.nameEn}` : provider.code}
              </option>
            ))}
          </NativeSelect>
        </label>
        <label className="flex flex-col gap-1 text-[13px] text-ink-2">
          {t('reports.soa.from')}
          <Input
            type="date"
            value={draft.from}
            onChange={(event) => setDraft((current) => ({ ...current, from: event.target.value }))}
            className="h-8 w-40"
            data-testid="reports-soa-from"
          />
        </label>
        <label className="flex flex-col gap-1 text-[13px] text-ink-2">
          {t('reports.soa.to')}
          <Input
            type="date"
            value={draft.to}
            onChange={(event) => setDraft((current) => ({ ...current, to: event.target.value }))}
            className="h-8 w-40"
            data-testid="reports-soa-to"
          />
        </label>
        <Button type="submit" variant="outline" size="sm" className="h-8" data-testid="reports-soa-apply">
          {t('reports.soa.apply')}
        </Button>
      </form>
      {providers.isError ? <p className="text-xs text-ink-3">{t('reports.soa.noProviders')}</p> : null}

      {partyId === '' ? (
        <EmptyState icon={FileText} title={t('reports.soa.choose')} description={t('reports.soa.chooseDetail')} />
      ) : statement.isPending ? (
        <Skeleton className="h-64 w-full bg-subtle" aria-hidden />
      ) : statement.isError || !statement.data ? (
        <ProblemAlert error={statement.error} title={t('reports.soa.loadError')} onRetry={() => void statement.refetch()} />
      ) : (
        <StatementBody soa={statement.data} />
      )}
    </section>
  )
}

function StatementBody({ soa }: { soa: StatementOfAccount }) {
  const totals = statementTotals(soa)
  const rows = useMemo<LineRow[]>(() => soa.lines.map((line, index) => ({ ...line, index })), [soa.lines])
  const columns = useMemo<DataTableColumn<LineRow>[]>(
    () => [
      { id: 'date', header: t('reports.soa.col.date'), width: 110, cell: (row) => <BusinessDate value={row.date} /> },
      { id: 'document', header: t('reports.soa.col.document'), width: 170, cell: (row) => documentTypeLabel(row.documentType) },
      {
        id: 'reference',
        header: t('reports.soa.col.reference'),
        width: 170,
        cell: (row) =>
          row.journalId && row.documentRef ? (
            <Link to={`/app/journals/${row.journalId}`} className="underline-offset-2 hover:underline">
              <CodeId value={row.documentRef} />
            </Link>
          ) : row.documentRef ? (
            <CodeId value={row.documentRef} />
          ) : (
            '—'
          ),
      },
      { id: 'description', header: t('reports.soa.col.description'), minWidth: 200, cell: (row) => <BidiText className="truncate">{row.description ?? ''}</BidiText> },
      { id: 'debit', header: t('reports.soa.col.debit'), numeric: true, width: 140, cell: (row) => (row.debitMinor ? <MoneyCell minor={row.debitMinor} currency={soa.currency} /> : '') },
      { id: 'credit', header: t('reports.soa.col.credit'), numeric: true, width: 140, cell: (row) => (row.creditMinor ? <MoneyCell minor={row.creditMinor} currency={soa.currency} /> : '') },
      { id: 'balance', header: t('reports.soa.col.balance'), numeric: true, width: 150, cell: (row) => <MoneyCell minor={row.balanceMinor} currency={soa.currency} strong /> },
    ],
    [soa.currency],
  )

  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0 space-y-0.5">
          <p className="flex flex-wrap items-center gap-2 text-sm font-semibold text-ink">
            {soa.partyCode ? <CodeId value={soa.partyCode} /> : null}
            <span>{soa.partyNameEn ?? partyName(soa)}</span>
            {soa.partyNameAr ? <BidiText className="font-arabic font-normal text-ink-2">{soa.partyNameAr}</BidiText> : null}
          </p>
          <p className="text-xs text-ink-3">{rangeLabel(soa.from, soa.to)}</p>
        </div>
        <div className="flex flex-wrap gap-2">
          <Button variant="outline" size="sm" asChild>
            <Link to={statementPrintHref(soa.partyId, soa.from, soa.to)} data-testid="reports-soa-print">
              <Printer aria-hidden />
              {t('reports.soa.print')}
            </Link>
          </Button>
          <Button variant="outline" size="sm" data-testid="reports-soa-csv" onClick={() => downloadText(statementFileName(soa), statementCsv(soa))}>
            <Download aria-hidden />
            {t('reports.soa.csv')}
          </Button>
        </div>
      </div>
      <KeyValue
        columns={2}
        className="panel p-3 sm:grid-cols-4"
        items={[
          { label: t('reports.soa.opening'), value: <Money minor={soa.openingBalanceMinor} currency={soa.currency} data-testid="reports-soa-opening" />, numeric: true },
          { label: t('reports.soa.debits'), value: <Money minor={totals.debitMinor} currency={soa.currency} />, numeric: true },
          { label: t('reports.soa.credits'), value: <Money minor={totals.creditMinor} currency={soa.currency} />, numeric: true },
          {
            label: t('reports.soa.closing'),
            value: <Money minor={soa.closingBalanceMinor} currency={soa.currency} strong data-testid="reports-soa-closing" />,
            numeric: true,
            hint: t('reports.soa.balanceHint'),
          },
        ]}
      />
      <DataTable
        label={t('reports.soa.tableLabel')}
        columns={columns}
        rows={rows}
        getRowId={(row) => String(row.index)}
        rowTestId={(row) => `reports-soa-line-${row.index}`}
        empty={{ icon: FileText, title: t('reports.soa.empty'), description: t('reports.soa.emptyDetail') }}
        totals={{
          description: t('reports.soa.print.totals'),
          debit: <MoneyCell minor={totals.debitMinor} currency={soa.currency} />,
          credit: <MoneyCell minor={totals.creditMinor} currency={soa.currency} />,
          balance: <MoneyCell minor={soa.closingBalanceMinor} currency={soa.currency} strong />,
        }}
      />
      {soa.aging && soa.aging.length > 0 ? (
        <div className="space-y-1.5">
          <h3 className="eyebrow">{t('reports.soa.aging')}</h3>
          <ul className="flex flex-wrap gap-2">
            {soa.aging.map((bucket) => (
              <li key={bucket.key} className="panel flex items-baseline gap-2 px-3 py-1.5 text-[13px]">
                <span className="text-ink-3">{bucketLabel(bucket)}</span>
                <Money minor={bucket.amountMinor} currency={soa.currency} />
              </li>
            ))}
          </ul>
        </div>
      ) : null}
    </div>
  )
}
