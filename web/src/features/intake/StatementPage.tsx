import { useInfiniteQuery } from '@tanstack/react-query'
import { ArrowRight, FileText, GitCompare } from 'lucide-react'
import { useMemo, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { CodeId } from '@/components/kit/CodeId'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { KeyValue } from '@/components/kit/KeyValue'
import { Money, MoneyCell } from '@/components/kit/Money'
import { Num } from '@/components/kit/Num'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { Button } from '@/components/ui/button'
import { Spinner } from '@/components/ui/spinner'
import { Switch } from '@/components/ui/switch'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs'
import {
  type ChangeType,
  type LineChange,
  type SettlementLine,
  type StatementLine,
  settlementQuery,
  statementDiffQuery,
  statementQuery,
  statementsQuery,
} from '@/features/intake/api'
import { DEFAULT_CURRENCY, TotalsTable } from '@/features/intake/OracleReport'
import { overcharges, totalChecks } from '@/features/intake/statement-model'
import { partyName, useParties } from '@/features/intake/parties'
import { CHANGE_TYPE, codeLabel, SETTLEMENT_STATUS, STATEMENT_STATE } from '@/features/intake/statuses'
import { q } from '@/features/intake/testids'
import { NativeSelect } from '@/features/intake/ui'
import { t, tOr } from '@/i18n'

function chargedFees(line: SettlementLine): number {
  return Object.values(line.fees ?? {}).reduce((sum, fee) => sum + (fee?.chargedMinor ?? 0), 0)
}

function changeAwb(change: LineChange): string {
  return change.after?.awb ?? change.before?.awb ?? change.after?.reference ?? change.before?.reference ?? change.lineKey ?? ''
}

/** Screen 9 (PRODUCT 10.4): lines, settlement results, fee checks, revision history and the revision diff. */
export function StatementPage() {
  const { id = '' } = useParams()
  const navigate = useNavigate()
  const parties = useParties()
  const detail = useInfiniteQuery(statementQuery(id))
  const statement = detail.data?.pages[0]?.statement
  const currency = statement?.currency ?? DEFAULT_CURRENCY
  const isRemittance = statement?.kind === 'REMITTANCE'
  const hasPrevious = !!statement?.supersedesStatementId || (statement?.revision ?? 1) > 1
  const [tab, setTab] = useState('lines')
  const [onlyExceptions, setOnlyExceptions] = useState(false)

  const exceptionLines = useInfiniteQuery({ ...settlementQuery(id, true), enabled: isRemittance })
  const settlement = useInfiniteQuery({ ...settlementQuery(id, onlyExceptions), enabled: isRemittance && tab === 'settlement' })
  const revisions = useInfiniteQuery({ ...statementsQuery({ q: statement?.statementKey, includePending: true }), enabled: !!statement?.statementKey })

  const lines = useMemo(() => (detail.data ? detail.data.pages.flatMap((page) => page.lines?.items ?? []) : []), [detail.data])
  const settlementSummary = exceptionLines.data?.pages[0]
  const failedFees = useMemo(() => overcharges((exceptionLines.data?.pages ?? []).flatMap((page) => page.lines?.items ?? [])), [exceptionLines.data])

  if (detail.isPending) {
    return (
      <div className="flex items-center gap-2 p-6 text-sm text-ink-2" role="status">
        <Spinner /> {t('intake.statement.loading')}
      </div>
    )
  }
  if (detail.error || !statement) {
    return (
      <div className="flex flex-col gap-4">
        <PageHeader title={t('intake.statement.title')} description={t('intake.statement.summary')} />
        <ProblemAlert error={detail.error} title={detail.error ? undefined : t('intake.statement.notFound')} onRetry={() => void detail.refetch()} />
      </div>
    )
  }

  const totals = totalChecks(detail.data?.pages[0]?.declaredTotals as Record<string, unknown> | undefined, detail.data?.pages[0]?.computedTotals as Record<string, unknown> | undefined)
  const footing = settlementSummary?.footing
  const history = (revisions.data?.pages ?? [])
    .flatMap((page) => page.items)
    .filter((candidate) => candidate.statementKey === statement.statementKey)
    .toSorted((a, b) => (b.revision ?? 0) - (a.revision ?? 0))

  const lineColumns: DataTableColumn<StatementLine>[] = [
    { id: 'line', header: t('intake.statement.col.line'), width: 64, numeric: true, cell: (line) => <Num value={line.lineNo} /> },
    { id: 'type', header: t('intake.statement.col.type'), width: 110, cell: (line) => (line.lineType ? tOr(`intake.lineType.${line.lineType}`, line.lineType) : '—') },
    { id: 'awb', header: t('intake.statement.col.awb'), width: 150, cell: (line) => (line.awb ? <CodeId value={line.awb} /> : <span className="text-ink-3">—</span>) },
    { id: 'reference', header: t('intake.statement.col.reference'), width: 150, cell: (line) => <BidiText className="truncate">{line.reference ?? ''}</BidiText> },
    { id: 'description', header: t('intake.statement.col.description'), minWidth: 200, cell: (line) => <BidiText className="truncate">{line.description ?? ''}</BidiText> },
    { id: 'date', header: t('intake.statement.col.date'), width: 120, cell: (line) => <BusinessDate value={line.txnDate ?? line.valueDate} /> },
    {
      id: 'amount',
      header: t('intake.statement.col.amount'),
      width: 150,
      numeric: true,
      cell: (line) => (line.amountMinor !== undefined ? <MoneyCell minor={line.amountMinor} currency={line.currency ?? currency} showCurrency={false} /> : '—'),
    },
    { id: 'row', header: t('intake.statement.col.sourceRow'), width: 64, numeric: true, cell: (line) => <Num value={line.sourceRow} /> },
  ]

  const settlementColumns: DataTableColumn<SettlementLine>[] = [
    { id: 'line', header: t('intake.statement.col.line'), width: 56, numeric: true, cell: (line) => <Num value={line.lineNo} /> },
    { id: 'awb', header: t('intake.statement.col.awb'), width: 140, cell: (line) => <CodeId value={line.awb ?? '—'} /> },
    {
      id: 'order',
      header: t('intake.statement.col.order'),
      width: 110,
      cell: (line) => <span className="font-mono text-xs">{line.orderNumber ?? '—'}</span>,
    },
    { id: 'match', header: t('intake.statement.col.match'), width: 130, cell: (line) => tOr(`intake.match.${line.matchMethod ?? 'NONE'}`, line.matchMethod ?? '') },
    { id: 'expected', header: t('intake.statement.col.expectedCod'), width: 130, numeric: true, cell: (line) => (line.expectedCodMinor !== undefined ? <MoneyCell minor={line.expectedCodMinor} currency={line.currency ?? currency} showCurrency={false} /> : '—') },
    { id: 'collected', header: t('intake.statement.col.collected'), width: 130, numeric: true, cell: (line) => (line.codCollectedMinor !== undefined ? <MoneyCell minor={line.codCollectedMinor} currency={line.currency ?? currency} showCurrency={false} /> : '—') },
    { id: 'fees', header: t('intake.statement.col.fees'), width: 120, numeric: true, cell: (line) => <MoneyCell minor={chargedFees(line)} currency={line.currency ?? currency} showCurrency={false} /> },
    { id: 'net', header: t('intake.statement.col.net'), width: 130, numeric: true, cell: (line) => (line.netMinor !== undefined ? <MoneyCell minor={line.netMinor} currency={line.currency ?? currency} showCurrency={false} /> : '—') },
    { id: 'variance', header: t('intake.statement.col.variance'), width: 120, numeric: true, cell: (line) => (line.varianceMinor ? <MoneyCell minor={line.varianceMinor} currency={line.currency ?? currency} showCurrency={false} sign="always" /> : '—') },
    {
      id: 'exceptions',
      header: t('intake.statement.col.exceptions'),
      minWidth: 180,
      cell: (line) => (
        <span className="flex flex-wrap gap-1">
          {(line.exceptionTypes ?? []).map((type) => (
            <StatusChip key={type} tone="caution" label={tOr(`disputes.type.${type}`, type)} state={type} />
          ))}
        </span>
      ),
    },
    { id: 'status', header: t('intake.statement.col.status'), width: 110, cell: (line) => <StatusChip {...statusChipProps(SETTLEMENT_STATUS, line.status)} /> },
  ]

  return (
    <div className="flex flex-col gap-4" data-testid="statement-page">
      <PageHeader
        title={statement.statementKey ?? statement.statementRef ?? t('intake.statement.title')}
        eyebrow={`${codeLabel('kind', statement.kind)} · ${t('intake.statement.title')}`}
        description={t('intake.statement.summary')}
        meta={<StatusChip {...statusChipProps(STATEMENT_STATE, statement.state)} size="md" data-testid="statement-state" />}
        actions={
          statement.supersededByStatementId ? (
            <Button asChild variant="outline" size="sm">
              <Link to={`/app/statements/${statement.supersededByStatementId}`} data-testid="statement-superseded-by">
                {t('intake.statement.supersededBy')}
                <ArrowRight aria-hidden className="rtl:rotate-180" />
              </Link>
            </Button>
          ) : undefined
        }
      />

      <div className="grid gap-4 lg:grid-cols-[minmax(0,3fr)_minmax(0,2fr)]">
        <section className="panel p-4">
          <KeyValue
            columns={3}
            items={[
              { label: t('intake.statement.kind'), value: codeLabel('kind', statement.kind) },
              { label: t('intake.imports.col.counterparty'), value: <BidiText>{statement.counterpartyPartyId ? partyName(parties.byId.get(statement.counterpartyPartyId)) : '—'}</BidiText> },
              { label: t('intake.statement.date'), value: <BusinessDate value={statement.statementDate} /> },
              {
                label: t('intake.statement.period'),
                value: (
                  <span>
                    <BusinessDate value={statement.periodStart} /> – <BusinessDate value={statement.periodEnd} />
                  </span>
                ),
              },
              { label: t('intake.statement.revision'), value: <Num value={statement.revision} data-testid="statement-revision" />, numeric: true },
              { label: t('intake.statement.lines'), value: <Num value={statement.lineCount} />, numeric: true },
              ...(statement.declaredNetMinor !== undefined ? [{ label: t('intake.statement.declaredNet'), value: <Money minor={statement.declaredNetMinor} currency={currency} />, numeric: true }] : []),
              ...(statement.computedNetMinor !== undefined ? [{ label: t('intake.statement.computedNet'), value: <Money minor={statement.computedNetMinor} currency={currency} data-testid="statement-computed-net" />, numeric: true }] : []),
              ...(statement.accountRef ? [{ label: t('intake.statement.account'), value: <CodeId value={statement.accountRef} /> }] : []),
              ...(statement.openingBalanceMinor !== undefined ? [{ label: t('intake.statement.opening'), value: <Money minor={statement.openingBalanceMinor} currency={currency} />, numeric: true }] : []),
              ...(statement.closingBalanceMinor !== undefined ? [{ label: t('intake.statement.closing'), value: <Money minor={statement.closingBalanceMinor} currency={currency} />, numeric: true }] : []),
              ...(statement.supersedesStatementId
                ? [{ label: t('intake.statement.supersedes'), value: <Link className="underline" to={`/app/statements/${statement.supersedesStatementId}`}>{t('intake.statement.openRevision', { revision: (statement.revision ?? 2) - 1 })}</Link> }]
                : []),
            ]}
          />
        </section>
        <section className="panel flex flex-col gap-2 p-4" aria-labelledby="statement-totals-title">
          <h2 id="statement-totals-title" className="text-sm font-semibold">
            {t('intake.statement.totals')}
          </h2>
          <TotalsTable totals={totals} currency={currency} testId="statement-totals" />
          {isRemittance && settlementSummary ? (
            <dl className="grid grid-cols-2 gap-x-3 gap-y-1 border-t border-line pt-2 text-sm" data-testid="statement-settlement-summary">
              <dt className="text-ink-3">{t('intake.statement.settlement.status')}</dt>
              <dd>
                <StatusChip {...statusChipProps(SETTLEMENT_STATUS, settlementSummary.status)} />
              </dd>
              <dt className="text-ink-3">{t('intake.statement.settlement.footing')}</dt>
              <dd data-testid="statement-footing" data-foots={footing?.foots === false ? 'false' : 'true'}>
                {footing?.foots === false ? (
                  <span className="text-negative">{t('intake.statement.settlement.doesNotFoot', { amount: '' })} <Money minor={footing.differenceMinor ?? 0} currency={currency} /></span>
                ) : (
                  t('intake.statement.settlement.foots')
                )}
              </dd>
              <dt className="text-ink-3">{t('intake.statement.settlement.matched')}</dt>
              <dd>
                <Num value={settlementSummary.totals?.matchedCount} /> / <Num value={settlementSummary.totals?.lineCount} />
              </dd>
              <dt className="text-ink-3">{t('intake.statement.settlement.exceptions')}</dt>
              <dd>
                <Num value={settlementSummary.totals?.exceptionLineCount} />
              </dd>
              {settlementSummary.totals?.varianceMinor ? (
                <>
                  <dt className="text-ink-3">{t('intake.statement.settlement.variance')}</dt>
                  <dd>
                    <Money minor={settlementSummary.totals.varianceMinor} currency={currency} sign="always" />
                  </dd>
                </>
              ) : null}
            </dl>
          ) : null}
        </section>
      </div>

      {isRemittance ? <FeeChecks failed={failedFees} currency={currency} loading={exceptionLines.isPending} /> : null}

      {hasPrevious ? <DiffSection statementId={id} currency={currency} previousRevision={(statement.revision ?? 2) - 1} /> : null}

      <Tabs value={tab} onValueChange={setTab}>
        <TabsList>
          <TabsTrigger value="lines" data-testid="statement-tab-lines">
            <FileText aria-hidden />
            {t('intake.statement.tab.lines')}
          </TabsTrigger>
          {isRemittance ? (
            <TabsTrigger value="settlement" data-testid="statement-tab-settlement">
              {t('intake.statement.tab.settlement')}
            </TabsTrigger>
          ) : null}
          <TabsTrigger value="history" data-testid="statement-tab-history">
            <GitCompare aria-hidden />
            {t('intake.statement.tab.history')}
          </TabsTrigger>
        </TabsList>
        <TabsContent value="lines">
          <DataTable
            label={t('intake.statement.lines.label')}
            columns={lineColumns}
            rows={lines}
            getRowId={(line) => line.id ?? String(line.lineNo)}
            rowTestId={(line) => `statement-line-${line.lineNo}`}
            hasMore={detail.hasNextPage}
            onLoadMore={() => void detail.fetchNextPage()}
            loadingMore={detail.isFetchingNextPage}
            totalCount={statement.lineCount}
            empty={{ title: t('intake.statement.lines.empty') }}
            data-testid="statement-lines"
          />
        </TabsContent>
        {isRemittance ? (
          <TabsContent value="settlement" className="flex flex-col gap-2">
            <label className="flex items-center gap-2 text-sm">
              <Switch checked={onlyExceptions} onCheckedChange={setOnlyExceptions} data-testid="statement-only-exceptions" />
              {t('intake.statement.settlement.onlyExceptions')}
            </label>
            <DataTable
              label={t('intake.statement.settlement.label')}
              columns={settlementColumns}
              rows={settlement.data ? settlement.data.pages.flatMap((page) => page.lines?.items ?? []) : []}
              getRowId={(line) => line.id ?? String(line.lineNo)}
              rowTestId={(line) => `statement-settlement-${q(line.awb ?? String(line.lineNo))}`}
              loading={settlement.isPending}
              error={settlement.error}
              onRetry={() => void settlement.refetch()}
              hasMore={settlement.hasNextPage}
              onLoadMore={() => void settlement.fetchNextPage()}
              loadingMore={settlement.isFetchingNextPage}
              onRowActivate={(line) => (line.shipmentId ? void navigate(`/app/orders?q=${encodeURIComponent(line.awb ?? '')}`) : undefined)}
              empty={{ title: t('intake.statement.settlement.empty'), description: t('intake.statement.settlement.emptyHint') }}
              data-testid="statement-settlement"
            />
          </TabsContent>
        ) : null}
        <TabsContent value="history">
          <section aria-labelledby="statement-history-title" className="panel p-4" data-testid="statement-history">
            <h2 id="statement-history-title" className="mb-2 text-sm font-semibold">
              {t('intake.statement.history.label', { key: statement.statementKey ?? '' })}
            </h2>
            {revisions.isPending ? (
              <Spinner />
            ) : history.length <= 1 ? (
              <p className="text-sm text-ink-3">{t('intake.statement.history.empty')}</p>
            ) : (
              <ol className="flex flex-col divide-y divide-line">
                {history.map((revision) => (
                  <li key={revision.id} className="flex flex-wrap items-center gap-3 py-2 text-sm" data-testid={`statement-revision-${revision.revision}`}>
                    <span className="w-14 font-medium tabular-nums">r{revision.revision}</span>
                    <StatusChip {...statusChipProps(STATEMENT_STATE, revision.state)} />
                    <BusinessDate value={revision.statementDate} />
                    {revision.computedNetMinor !== undefined ? <Money minor={revision.computedNetMinor} currency={revision.currency ?? currency} /> : null}
                    {revision.id === statement.id ? (
                      <span className="text-xs text-ink-3">{t('intake.statement.history.current')}</span>
                    ) : (
                      <Link className="text-xs underline" to={`/app/statements/${revision.id}`}>
                        {t('intake.statement.openRevision', { revision: revision.revision ?? '' })}
                      </Link>
                    )}
                  </li>
                ))}
              </ol>
            )}
          </section>
        </TabsContent>
      </Tabs>
    </div>
  )
}

/**
 * Fees above the contract, every one in view (not virtualized): the tour reads the expected and charged amounts of the
 * planted overcharges here by `statement-fee-expected-<awb>-<feeType>` and `statement-fee-charged-<awb>-<feeType>`.
 */
function FeeChecks({ failed, currency, loading }: { failed: ReturnType<typeof overcharges>; currency: string; loading: boolean }) {
  return (
    <section className="panel flex flex-col gap-2 p-4" aria-labelledby="statement-fees-title" data-testid="statement-fee-checks">
      <h2 id="statement-fees-title" className="text-sm font-semibold">
        {t('intake.statement.fees.title')}
      </h2>
      <p className="text-xs text-ink-3">{t('intake.statement.fees.hint')}</p>
      {loading ? (
        <Spinner />
      ) : failed.length === 0 ? (
        <p className="text-sm text-ink-2">{t('intake.statement.fees.none')}</p>
      ) : (
        <table className="w-full text-sm">
          <thead>
            <tr className="border-b border-line text-xs text-ink-3">
              <th scope="col" className="py-1.5 text-start font-medium">
                {t('intake.statement.col.awb')}
              </th>
              <th scope="col" className="py-1.5 text-start font-medium">
                {t('intake.statement.fees.col.fee')}
              </th>
              <th scope="col" className="py-1.5 text-end font-medium">
                {t('intake.statement.fees.col.expected')}
              </th>
              <th scope="col" className="py-1.5 text-end font-medium">
                {t('intake.statement.fees.col.charged')}
              </th>
              <th scope="col" className="py-1.5 text-end font-medium">
                {t('intake.statement.fees.col.over')}
              </th>
            </tr>
          </thead>
          <tbody>
            {failed.map(({ line, feeType, expected, charged }) => {
              const key = `${q(line.awb ?? String(line.lineNo))}-${q(feeType)}`
              const lineCurrency = line.currency ?? currency
              return (
                <tr key={key} className="border-b border-line last:border-b-0" data-testid={`statement-fee-${key}`}>
                  <td className="py-1.5">
                    <CodeId value={line.awb ?? '—'} />
                  </td>
                  <td className="py-1.5">{tOr(`intake.fee.${feeType}`, feeType)}</td>
                  <td className="py-1.5 text-end">
                    <Money minor={expected} currency={lineCurrency} data-testid={`statement-fee-expected-${key}`} />
                  </td>
                  <td className="py-1.5 text-end">
                    <Money minor={charged} currency={lineCurrency} data-testid={`statement-fee-charged-${key}`} />
                  </td>
                  <td className="py-1.5 text-end text-negative">
                    <Money minor={charged - expected} currency={lineCurrency} sign="always" />
                  </td>
                </tr>
              )
            })}
          </tbody>
        </table>
      )}
    </section>
  )
}

const DIFF_FILTERS: readonly ('' | ChangeType)[] = ['', 'ADDED', 'REMOVED', 'CHANGED']

/** The revision diff: added, removed and changed lines with their amounts and the fields that changed. */
function DiffSection({ statementId, currency, previousRevision }: { statementId: string; currency: string; previousRevision: number }) {
  const diff = useInfiniteQuery(statementDiffQuery(statementId, null))
  const [filter, setFilter] = useState<'' | ChangeType>('')
  const first = diff.data?.pages[0]
  const summary = first?.summary
  const changes = (diff.data?.pages ?? []).flatMap((page) => page.changes?.items ?? []).filter((change) => !filter || change.change === filter)

  return (
    <section className="panel flex flex-col gap-3 p-4" aria-labelledby="statement-diff-title" data-testid="statement-diff">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 id="statement-diff-title" className="text-sm font-semibold">
          {t('intake.statement.diff.title', { revision: first?.previous?.revision ?? previousRevision })}
        </h2>
        <label className="flex items-center gap-2 text-xs text-ink-2">
          {t('intake.statement.diff.filter')}
          <NativeSelect value={filter} onChange={(event) => setFilter(event.target.value as '' | ChangeType)} className="w-40" data-testid="statement-diff-filter">
            {DIFF_FILTERS.map((code) => (
              <option key={code || 'all'} value={code}>
                {code ? t(CHANGE_TYPE[code].label) : t('intake.statement.diff.all')}
              </option>
            ))}
          </NativeSelect>
        </label>
      </div>
      {diff.isPending ? (
        <Spinner />
      ) : diff.error ? (
        <ProblemAlert error={diff.error} onRetry={() => void diff.refetch()} />
      ) : (
        <>
          {summary ? (
            <p className="flex flex-wrap items-center gap-3 text-sm text-ink-2" data-testid="statement-diff-summary">
              <span>{t('intake.statement.diff.summary', { added: summary.added ?? 0, removed: summary.removed ?? 0, changed: summary.changed ?? 0, unchanged: summary.unchanged ?? 0 })}</span>
              {summary.netDeltaMinor !== undefined ? (
                <span>
                  {t('intake.statement.diff.netDelta')}: <Money minor={summary.netDeltaMinor} currency={summary.currency ?? currency} sign="always" strong />
                </span>
              ) : null}
            </p>
          ) : null}
          {changes.length === 0 ? (
            <p className="text-sm text-ink-3">{t('intake.statement.diff.empty')}</p>
          ) : (
            <div className="scroll-thin max-h-[28rem] overflow-auto">
              <table className="w-full text-sm">
                <caption className="sr-only">{t('intake.statement.diff.label')}</caption>
                <thead className="sticky top-0 bg-surface">
                  <tr className="border-b border-line text-xs text-ink-3">
                    <th scope="col" className="py-1.5 text-start font-medium">
                      {t('intake.statement.col.change')}
                    </th>
                    <th scope="col" className="py-1.5 text-start font-medium">
                      {t('intake.statement.col.awb')}
                    </th>
                    <th scope="col" className="py-1.5 text-end font-medium">
                      {t('intake.statement.col.before')}
                    </th>
                    <th scope="col" className="py-1.5 text-end font-medium">
                      {t('intake.statement.col.after')}
                    </th>
                    <th scope="col" className="py-1.5 text-end font-medium">
                      {t('intake.statement.col.delta')}
                    </th>
                    <th scope="col" className="py-1.5 ps-4 text-start font-medium">
                      {t('intake.statement.col.fields')}
                    </th>
                  </tr>
                </thead>
                <tbody>
                  {changes.map((change) => {
                    const awb = changeAwb(change)
                    const before = change.before?.amountMinor
                    const after = change.after?.amountMinor
                    const lineCurrency = change.after?.currency ?? change.before?.currency ?? currency
                    return (
                      <tr key={change.lineKey ?? awb} className="border-b border-line align-top last:border-b-0" data-testid={`statement-diff-row-${q(awb)}`} data-change={change.change}>
                        <td className="py-1.5">
                          <StatusChip {...statusChipProps(CHANGE_TYPE, change.change)} />
                        </td>
                        <td className="py-1.5">
                          <CodeId value={awb} />
                        </td>
                        <td className="py-1.5 text-end">{before !== undefined ? <Money minor={before} currency={lineCurrency} showCurrency={false} /> : '—'}</td>
                        <td className="py-1.5 text-end">{after !== undefined ? <Money minor={after} currency={lineCurrency} showCurrency={false} /> : '—'}</td>
                        <td className="py-1.5 text-end">
                          <Money minor={(after ?? 0) - (before ?? 0)} currency={lineCurrency} showCurrency={false} sign="always" />
                        </td>
                        <td className="py-1.5 ps-4 text-xs text-ink-2">
                          {(change.fields ?? []).length > 0 ? (
                            <ul>
                              {(change.fields ?? []).map((field) => (
                                <li key={field.path}>
                                  <span className="font-mono">{field.path}</span>: <BidiText>{field.before ?? '—'}</BidiText> → <BidiText>{field.after ?? '—'}</BidiText>
                                </li>
                              ))}
                            </ul>
                          ) : null}
                        </td>
                      </tr>
                    )
                  })}
                </tbody>
              </table>
            </div>
          )}
          {diff.hasNextPage ? (
            <Button variant="outline" size="sm" onClick={() => void diff.fetchNextPage()} disabled={diff.isFetchingNextPage} className="self-start">
              {t('kit.table.loadMore')}
            </Button>
          ) : null}
        </>
      )}
    </section>
  )
}

