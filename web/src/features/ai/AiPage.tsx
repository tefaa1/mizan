import { useInfiniteQuery, useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { DataTable, type DataTableColumn, PageHeader, ProblemAlert } from '@/components/kit'
import { Progress } from '@/components/ui/progress'
import { Skeleton } from '@/components/ui/skeleton'
import { Switch } from '@/components/ui/switch'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs'
import { useSession } from '@/features/auth/session'
import { formatDateTime, t, tOr } from '@/i18n'
import { humanize } from '@/lib/format'
import { flattenPages } from '@/lib/query'
import { NotFoundPage } from '@/pages/NotFoundPage'
import { AiBadge, AiModeBadge } from './AiGate'
import { AiTraceDrawer, FallbackChip, tokensLabel } from './AiTraceDrawer'
import { callsQuery, costLabel, summaryQuery, usd, useAiStatus, useSetTenantAi } from './api'
import type { AiBudgetScope, AiCall, AiStatus } from './types'

/** Screen 43 (r3 3.12): the workspace switch, budgets, metered calls with their traces, and the month's usage. */
export function AiPage() {
  const status = useAiStatus()
  if (!status) return <Skeleton className="h-64 w-full" />
  // no marker here: with the global mode off nothing on any screen may carry one
  if (status.mode === 'off') return <NotFoundPage inShell home="/app" />
  return <AiAdminPage status={status} />
}

function AiAdminPage({ status }: { status: AiStatus }) {
  const [trace, setTrace] = useState<string | null>(null)
  const month = status.budget?.month ?? ''
  return (
    <div data-ai-admin="" data-testid="ai-page" className="space-y-5">
      <PageHeader eyebrow={t('ai.page.eyebrow')} title={t('ai.page.title')} description={t('ai.page.summary')} meta={<AiModeBadge />} />
      <SwitchAndBudgets status={status} />
      <Tabs defaultValue="calls">
        <TabsList>
          <TabsTrigger value="calls" data-testid="ai-tab-calls">
            {t('ai.tabs.calls')}
          </TabsTrigger>
          <TabsTrigger value="usage" data-testid="ai-tab-usage">
            {t('ai.tabs.usage')}
          </TabsTrigger>
        </TabsList>
        <TabsContent value="calls">
          <CallsTable month={month} onOpen={setTrace} />
        </TabsContent>
        <TabsContent value="usage">
          <UsageSummary month={month} />
        </TabsContent>
      </Tabs>
      <AiTraceDrawer correlationId={trace} onClose={() => setTrace(null)} />
    </div>
  )
}

function SwitchAndBudgets({ status }: { status: AiStatus }) {
  const { can } = useSession()
  const set = useSetTenantAi()
  const budget = status.budget
  return (
    <section className="panel grid gap-5 p-4 md:grid-cols-2">
      <div className="space-y-2 text-[13px]">
        <div className="flex items-center gap-3">
          <Switch
            id="ai-tenant-switch"
            data-testid="ai-tenant-switch"
            checked={status.tenantEnabled ?? false}
            disabled={!can('admin:settings') || set.isPending}
            onCheckedChange={(on) => set.mutate(on)}
          />
          <label htmlFor="ai-tenant-switch" className="font-medium text-ink">
            {t('ai.switch.label')}
          </label>
        </div>
        <p className="text-ink-3">{t(can('admin:settings') ? 'ai.switch.hint' : 'ai.switch.adminOnly')}</p>
        <p className="text-ink-3">
          {t('ai.page.facts', { model: status.model ?? '—', version: status.fixtureSetVersion ?? '—' })}
        </p>
        {set.error ? <ProblemAlert error={set.error} /> : null}
      </div>
      <div className="space-y-3" data-testid="ai-budgets">
        {status.mode === 'mock' ? (
          <p className="text-[13px] text-ink-3" data-testid="ai-budget-meter">
            {t('ai.budget.replay')}
          </p>
        ) : budget ? (
          <>
            <BudgetMeter label={t('ai.budget.tenant')} scope={budget.tenant} />
            {Object.entries(budget.useCases).map(([key, scope]) => (scope ? <BudgetMeter key={key} label={tOr(`ai.feature.${key}`, key)} scope={scope} /> : null))}
          </>
        ) : null}
      </div>
    </section>
  )
}

function BudgetMeter({ label, scope }: { label: string; scope: AiBudgetScope }) {
  const percent = scope.limitUsdMicros > 0 ? Math.min(100, (scope.spentUsdMicros / scope.limitUsdMicros) * 100) : 100
  return (
    <div data-testid="ai-budget-meter" data-state={scope.state} className="space-y-1 text-[13px]">
      <div className="flex justify-between">
        <span>{label}</span>
        <span className="tabular-nums">{t('ai.budget.of', { spent: usd(scope.spentUsdMicros), limit: usd(scope.limitUsdMicros) })}</span>
      </div>
      <Progress value={percent} aria-label={label} />
    </div>
  )
}

const labelOfUseCase = (useCase: string) => tOr(`ai.useCase.${useCase}`, useCase)

function CallsTable({ month, onOpen }: { month: string; onOpen: (correlationId: string) => void }) {
  const query = useInfiniteQuery(callsQuery(month))
  const columns: DataTableColumn<AiCall>[] = [
    { id: 'at', header: t('ai.col.time'), width: 170, cell: (call) => formatDateTime(call.createdAt) },
    { id: 'useCase', header: t('ai.col.useCase'), width: 170, cell: (call) => t('ai.trace.turn', { useCase: labelOfUseCase(call.useCase), turn: call.turn }) },
    {
      id: 'subject',
      header: t('ai.col.subject'),
      width: 130,
      cell: (call) => (
        <Link
          to={call.subjectType === 'IMPORT_FILE' && call.subjectId ? `/app/imports/${call.subjectId}/map` : '/app/workbench'}
          className="underline underline-offset-2"
          onClick={(event) => event.stopPropagation()}
        >
          {t(call.subjectType === 'IMPORT_FILE' ? 'ai.subject.file' : 'ai.subject.batch')}
        </Link>
      ),
    },
    { id: 'by', header: t('ai.col.requestedBy'), width: 140, cell: (call) => call.requestedBy.name },
    { id: 'badge', header: t('ai.col.source'), width: 200, cell: (call) => <AiBadge badge={call.badge} provenance={call.provenance} /> },
    {
      id: 'model',
      header: t('ai.col.model'),
      width: 170,
      cell: (call) => (
        <span className="inline-flex gap-1">
          {call.answeredModel ?? t('ai.trace.noModel')} {call.fallback ? <FallbackChip /> : null}
        </span>
      ),
    },
    { id: 'effort', header: t('ai.trace.effort'), width: 80, cell: (call) => call.effort },
    { id: 'tokens', header: t('ai.trace.tokens'), width: 150, cell: (call) => tokensLabel(call.usage.inputTokens, call.usage.outputTokens) },
    { id: 'latency', header: t('ai.trace.latency'), numeric: true, width: 100, cell: (call) => t('ai.trace.ms', { ms: call.latencyMs }) },
    { id: 'outcome', header: t('ai.col.outcome'), width: 170, cell: (call) => tOr(`ai.outcome.${call.outcome}`, humanize(call.outcome)) },
    { id: 'accepted', header: t('ai.col.accepted'), numeric: true, width: 100, cell: (call) => `${call.accepted}/${call.proposals}` },
    { id: 'cost', header: t('ai.trace.cost'), width: 150, cell: costLabel },
  ]
  return (
    <DataTable
      label={t('ai.tabs.calls')}
      data-testid="ai-usage-table"
      columns={columns}
      rows={flattenPages(query.data)}
      getRowId={(call) => call.id}
      loading={query.isPending}
      error={query.error}
      onRetry={() => void query.refetch()}
      hasMore={query.hasNextPage}
      loadingMore={query.isFetchingNextPage}
      onLoadMore={() => void query.fetchNextPage()}
      onRowActivate={(call) => onOpen(call.correlationId)}
      empty={{ title: t('ai.calls.empty') }}
    />
  )
}

function UsageSummary({ month }: { month: string }) {
  const query = useQuery(summaryQuery(month))
  if (query.isPending) return <Skeleton className="h-32 w-full" />
  if (query.error) return <ProblemAlert error={query.error} onRetry={() => void query.refetch()} />
  const summary = query.data.summary
  if (!summary) return null
  const perUnit = (micros: number | null) => (micros !== null ? usd(micros) : t(summary.unpricedCalls > 0 ? 'ai.cost.unknown' : 'ai.usage.noLive'))
  return (
    <div className="panel space-y-3 p-4 text-[13px]" data-testid="ai-usage-summary">
      <h2 className="text-sm font-semibold">{t('ai.usage.title', { month: summary.month })}</h2>
      <table className="w-full">
        <thead className="text-xs text-ink-3">
          <tr>
            {(['useCase', 'mode', 'calls', 'accepted', 'cost'] as const).map((column) => (
              <th key={column} className="py-1 text-start font-medium">
                {t(`ai.usage.col.${column}`)}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {summary.rows.map((row) => (
            <tr key={`${row.useCase}-${row.mode}`} className="border-t border-line">
              <td className="py-1.5">{labelOfUseCase(row.useCase)}</td>
              <td>{row.mode === 'LIVE' ? t('ai.usage.live') : t('ai.usage.replay')}</td>
              <td className="tabular-nums">{row.calls}</td>
              <td className="tabular-nums">{row.accepted}</td>
              <td>{costLabel({ billed: row.mode === 'LIVE', costUsdMicros: row.costUsdMicros })}</td>
            </tr>
          ))}
        </tbody>
      </table>
      <p data-testid="ai-usage-billed">
        {summary.billedUsdMicros === null
          ? t('ai.usage.unpriced', { count: summary.unpricedCalls, replays: summary.replayCalls })
          : t('ai.usage.billed', { cost: usd(summary.billedUsdMicros), replays: summary.replayCalls })}
      </p>
      <p>{t('ai.usage.perLayout', { cost: perUnit(summary.costPerAcceptedLayoutUsdMicros) })}</p>
      <p>{t('ai.usage.perSuggestion', { cost: perUnit(summary.costPerValidSuggestionUsdMicros) })}</p>
      <p className="text-ink-3">{t('ai.usage.estimate')}</p>
    </div>
  )
}
