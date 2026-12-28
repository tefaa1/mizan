import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { RotateCcw, Workflow } from 'lucide-react'
import { useId, useState } from 'react'
import { useSearchParams } from 'react-router'
import { toast } from 'sonner'
import { CodeId } from '@/components/kit/CodeId'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { Drawer } from '@/components/kit/Drawer'
import { KeyValue } from '@/components/kit/KeyValue'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { defineStatuses, statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { TimeAgo } from '@/components/kit/TimeAgo'
import { Button } from '@/components/ui/button'
import { Label } from '@/components/ui/label'
import { Spinner } from '@/components/ui/spinner'
import { Switch } from '@/components/ui/switch'
import { ToggleGroup, ToggleGroupItem } from '@/components/ui/toggle-group'
import { JOB_STATUSES, type Job, jobKeys, jobsApi } from '@/features/jobs/api'
import { t } from '@/i18n'
import { asPage } from '@/lib/api'
import { formatDateTime, formatNumber } from '@/lib/format'
import { flattenPages, pagedTotal } from '@/lib/query'
import { cn } from '@/lib/utils'

const REFRESH_MS = 5_000
const PAGE_SIZE = 50

const JOB_STATUS = defineStatuses({
  READY: { tone: 'progress', label: 'jobs.status.READY' },
  RUNNING: { tone: 'progress', label: 'jobs.status.RUNNING' },
  DONE: { tone: 'positive', label: 'jobs.status.DONE' },
  DEAD: { tone: 'negative', label: 'jobs.status.DEAD' },
})

const columns: DataTableColumn<Job>[] = [
  { id: 'type', header: t('jobs.col.type'), width: 240, cell: (job) => <CodeId value={job.type} /> },
  { id: 'status', header: t('jobs.col.status'), width: 110, cell: (job) => <StatusChip {...statusChipProps(JOB_STATUS, job.status)} /> },
  {
    id: 'attempts',
    header: t('jobs.col.attempts'),
    width: 96,
    numeric: true,
    cell: (job) => (
      <span className={cn(job.attempts >= job.maxAttempts && 'font-semibold')}>
        {job.attempts}
        <span className="text-ink-3"> / {job.maxAttempts}</span>
      </span>
    ),
  },
  { id: 'runAt', header: t('jobs.col.runAt'), width: 130, cell: (job) => <TimeAgo value={job.runAt} /> },
  {
    id: 'lastError',
    header: t('jobs.col.lastError'),
    cell: (job) =>
      job.lastError ? (
        <span className="block truncate font-mono text-xs text-ink-2" title={job.lastError}>
          {job.lastError}
        </span>
      ) : (
        <span className="text-ink-3">{'\u2014'}</span>
      ),
  },
  { id: 'updatedAt', header: t('jobs.col.updated'), width: 120, cell: (job) => <TimeAgo value={job.updatedAt} /> },
]

/** Admin page: the transactional job queue of this sandbox (outbox, retries, dead letters). */
export function JobsPage() {
  const [params, setParams] = useSearchParams()
  const status = params.get('status') ?? undefined
  const [autoRefresh, setAutoRefresh] = useState(true)
  const [opened, setOpened] = useState<Job | null>(null)
  const switchId = useId()

  const jobs = useInfiniteQuery({
    queryKey: jobKeys.list({ status }),
    initialPageParam: 0,
    queryFn: async ({ pageParam, signal }) => asPage(await jobsApi.list({ status, page: pageParam, size: PAGE_SIZE }, signal)),
    getNextPageParam: (last) => ((last.page + 1) * last.size < last.total ? last.page + 1 : undefined),
    refetchInterval: autoRefresh ? REFRESH_MS : false,
  })
  const stats = useQuery({
    queryKey: jobKeys.stats,
    queryFn: ({ signal }) => jobsApi.stats(signal),
    refetchInterval: autoRefresh ? REFRESH_MS : false,
  })
  const rows = flattenPages(jobs.data)
  // The open drawer follows the refreshed list while the job is listed (a retried job turns Ready).
  const listed = opened ? rows.find((job) => job.id === opened.id) : undefined
  if (opened && listed && Date.parse(listed.updatedAt) > Date.parse(opened.updatedAt)) setOpened(listed)

  return (
    <div>
      <PageHeader
        eyebrow={t('nav.section.admin')}
        title={t('jobs.title')}
        description={t('jobs.summary')}
        actions={
          <div className="flex items-center gap-2">
            <Switch id={switchId} checked={autoRefresh} onCheckedChange={setAutoRefresh} data-testid="jobs-auto-refresh" />
            <Label htmlFor={switchId} className="text-[13px] font-normal text-ink-2">
              {t('jobs.autoRefresh', { seconds: REFRESH_MS / 1000 })}
            </Label>
          </div>
        }
      />
      <div className="mb-3 flex flex-wrap items-center gap-2">
        <ToggleGroup
          type="single"
          variant="outline"
          size="sm"
          spacing={0}
          value={status ?? 'all'}
          onValueChange={(value) =>
            setParams(
              (current) => {
                const next = new URLSearchParams(current)
                if (value && value !== 'all') next.set('status', value)
                else next.delete('status')
                return next
              },
              { replace: true },
            )
          }
          aria-label={t('jobs.filter.status')}
        >
          <ToggleGroupItem value="all" className="px-2.5 text-xs">
            {t('jobs.status.all')}
          </ToggleGroupItem>
          {JOB_STATUSES.map((value) => (
            <ToggleGroupItem key={value} value={value} className="gap-1.5 px-2.5 text-xs">
              {t(`jobs.status.${value}`)}
              <span className="text-ink-3 tabular-nums">{stats.data?.[value] !== undefined ? formatNumber(stats.data[value]) : ''}</span>
            </ToggleGroupItem>
          ))}
        </ToggleGroup>
      </div>
      <DataTable
        data-testid="jobs-table"
        label={t('jobs.tableLabel')}
        columns={columns}
        rows={rows}
        getRowId={(job) => job.id}
        loading={jobs.isPending}
        error={jobs.error}
        onRetry={() => void jobs.refetch()}
        hasMore={jobs.hasNextPage}
        onLoadMore={() => void jobs.fetchNextPage()}
        loadingMore={jobs.isFetchingNextPage}
        totalCount={pagedTotal(jobs.data)}
        onRowActivate={(job) => setOpened(job)}
        selectedRowId={opened?.id ?? null}
        empty={{ icon: Workflow, title: status ? t('jobs.empty.filteredTitle') : t('jobs.empty.title'), description: t('jobs.empty.description') }}
      />
      <JobDrawer job={opened} onClose={() => setOpened(null)} onUpdated={setOpened} />
    </div>
  )
}

type JobDrawerProps = { job: Job | null; onClose: () => void; onUpdated: (job: Job) => void }

function JobDrawer({ job, onClose, onUpdated }: JobDrawerProps) {
  const queryClient = useQueryClient()
  const retry = useMutation({
    mutationFn: (id: string) => jobsApi.retry(id),
    meta: { silentError: true },
    onSuccess: async (updated) => {
      onUpdated(updated)
      toast.success(t('jobs.detail.retried'))
      await queryClient.invalidateQueries({ queryKey: jobKeys.all })
    },
  })
  return (
    <Drawer
      open={job !== null}
      onOpenChange={(open) => {
        if (!open) {
          retry.reset()
          onClose()
        }
      }}
      eyebrow={t('jobs.detail.eyebrow')}
      title={job ? <span className="code-id text-[15px]">{job.type}</span> : ''}
      footer={
        job?.status === 'DEAD' ? (
          <Button onClick={() => retry.mutate(job.id)} disabled={retry.isPending} data-testid="job-retry">
            {retry.isPending ? <Spinner /> : <RotateCcw aria-hidden />}
            {t('jobs.detail.retry')}
          </Button>
        ) : undefined
      }
      data-testid="job-drawer"
    >
      {job ? (
        <div className="space-y-5">
          {retry.isError ? <ProblemAlert error={retry.error} /> : null}
          <KeyValue
            layout="inline"
            items={[
              { label: t('jobs.detail.status'), value: <StatusChip {...statusChipProps(JOB_STATUS, job.status)} /> },
              { label: t('jobs.detail.attempts'), value: `${job.attempts} / ${job.maxAttempts}`, numeric: true },
              { label: t('jobs.detail.runAt'), value: formatDateTime(job.runAt, { seconds: true }), numeric: true },
              { label: t('jobs.detail.lockedAt'), value: formatDateTime(job.lockedAt, { seconds: true }), numeric: true },
              { label: t('jobs.detail.created'), value: formatDateTime(job.createdAt, { seconds: true }), numeric: true },
              { label: t('jobs.detail.id'), value: job.id, mono: true },
            ]}
          />
          {job.lastError ? (
            <section className="space-y-1.5">
              <h3 className="eyebrow">{t('jobs.detail.error')}</h3>
              <pre className="overflow-x-auto rounded-md border border-negative-line bg-negative-subtle p-3 font-mono text-[11px] leading-relaxed whitespace-pre-wrap text-ink">
                {job.lastError}
              </pre>
            </section>
          ) : null}
          <section className="space-y-1.5">
            <h3 className="eyebrow">{t('jobs.detail.payload')}</h3>
            <pre className="overflow-x-auto rounded-md border border-line bg-subtle p-3 font-mono text-[11px] leading-relaxed text-ink-2" dir="ltr">
              {JSON.stringify(job.payload ?? {}, null, 2)}
            </pre>
          </section>
        </div>
      ) : null}
    </Drawer>
  )
}
