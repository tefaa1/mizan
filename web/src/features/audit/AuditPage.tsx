import { useInfiniteQuery, useMutation } from '@tanstack/react-query'
import { Bot, Download, Filter, type LucideIcon, ScrollText, Server, UserRound, Workflow, X } from 'lucide-react'
import { type FormEvent, useState } from 'react'
import { useSearchParams } from 'react-router'
import { BidiText } from '@/components/kit/BidiText'
import { CodeId } from '@/components/kit/CodeId'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { Drawer } from '@/components/kit/Drawer'
import { KeyValue } from '@/components/kit/KeyValue'
import { PageHeader } from '@/components/kit/PageHeader'
import { StatusChip } from '@/components/kit/StatusChip'
import { TimeAgo } from '@/components/kit/TimeAgo'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { ToggleGroup, ToggleGroupItem } from '@/components/ui/toggle-group'
import { ACTOR_KINDS, type ActorKind, AUDIT_FILTER_KEYS, type AuditEvent, auditCsv, auditListQuery, verifyAuditChain } from '@/features/audit/api'
import { t } from '@/i18n'
import type { QueryParams } from '@/lib/api'
import { formatDateTime, shortId } from '@/lib/format'
import { flattenPages, pagedTotal } from '@/lib/query'

/** Actor kinds are not statuses: one neutral chip, told apart by icon and word. */
const ACTOR_ICONS: Record<ActorKind, LucideIcon> = { HUMAN: UserRound, RULE: Workflow, AI: Bot, SYSTEM: Server }

function actorKindLabel(kind: string | undefined): string {
  if (!kind) return t('audit.actor.SYSTEM')
  return (ACTOR_KINDS as readonly string[]).includes(kind) ? t(`audit.actor.${kind as ActorKind}`) : kind
}

/** Who acted: the person's name, or what kind of automation it was. */
function actorLabel(event: AuditEvent): string {
  if (event.actorName) return event.actorName
  if (event.actorKind === 'HUMAN' && event.actorUserId) return t('audit.actor.user', { id: shortId(event.actorUserId) })
  return actorKindLabel(event.actorKind)
}

function entityRef(id: string | undefined): string {
  if (!id) return ''
  return id.length > 12 ? shortId(id) : id
}

const columns: DataTableColumn<AuditEvent>[] = [
  { id: 'at', header: t('audit.col.when'), width: 120, cell: (event) => (event.at ? <TimeAgo value={event.at} /> : null) },
  {
    id: 'actor',
    header: t('audit.col.actor'),
    width: 220,
    cell: (event) => (
      <span className="flex min-w-0 items-center gap-2">
        <StatusChip tone="neutral" icon={ACTOR_ICONS[event.actorKind as ActorKind]} label={actorKindLabel(event.actorKind)} />
        <BidiText className={event.actorName ? 'truncate' : 'truncate text-ink-3'}>{actorLabel(event)}</BidiText>
      </span>
    ),
  },
  { id: 'action', header: t('audit.col.action'), width: 200, cell: (event) => <CodeId value={event.action ?? ''} /> },
  {
    id: 'entity',
    header: t('audit.col.entity'),
    width: 180,
    cell: (event) => (
      <span className="flex items-baseline gap-1.5 whitespace-nowrap" title={event.entityId}>
        <span className="text-ink-2">{event.entityType}</span>
        <span className="code-id text-ink-3">{entityRef(event.entityId)}</span>
      </span>
    ),
  },
  {
    id: 'summary',
    header: t('audit.col.summary'),
    cell: (event) => (event.summary ? <BidiText className="block truncate">{event.summary}</BidiText> : <span className="text-ink-3">{'—'}</span>),
  },
]

/** Downloads the loaded rows (what the filters show, as far as pages are loaded) as CSV. */
function downloadCsv(rows: readonly AuditEvent[]) {
  const blob = new Blob([`\uFEFF${auditCsv(rows)}`], { type: 'text/csv;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = 'audit-events.csv'
  link.click()
  URL.revokeObjectURL(url)
}

/** Screen 25: the append-only trail of who (person, rule or system) changed what in this sandbox. */
export function AuditPage() {
  const [params, setParams] = useSearchParams()
  const filters: QueryParams = Object.fromEntries(AUDIT_FILTER_KEYS.map((key) => [key, params.get(key) ?? undefined]))
  const hasFilters = AUDIT_FILTER_KEYS.some((key) => params.get(key))
  const events = useInfiniteQuery(auditListQuery(filters))
  const rows = flattenPages(events.data)
  const [selected, setSelected] = useState<AuditEvent | null>(null)

  const setFilters = (next: Partial<Record<(typeof AUDIT_FILTER_KEYS)[number], string | null>>) => {
    setParams(
      (current) => {
        const updated = new URLSearchParams(current)
        for (const [key, value] of Object.entries(next)) {
          if (value) updated.set(key, value)
          else updated.delete(key)
        }
        return updated
      },
      { replace: true },
    )
  }

  return (
    <div>
      <PageHeader
        eyebrow={t('nav.section.admin')}
        title={t('audit.title')}
        description={t('audit.summary')}
        actions={
          <Button variant="outline" size="sm" disabled={rows.length === 0} onClick={() => downloadCsv(rows)} data-testid="audit-export-csv">
            <Download aria-hidden />
            {t('audit.export.csv')}
          </Button>
        }
      />
      <AuditChain />
      <AuditToolbar params={params} hasFilters={hasFilters} setFilters={setFilters} />
      <DataTable
        data-testid="audit-table"
        label={t('audit.tableLabel')}
        columns={columns}
        rows={rows}
        getRowId={(event) => event.id ?? `${event.at}-${event.action}`}
        rowTestId={(event) => `audit-row-${event.id}`}
        loading={events.isPending}
        error={events.error}
        onRetry={() => void events.refetch()}
        hasMore={events.hasNextPage}
        onLoadMore={() => void events.fetchNextPage()}
        loadingMore={events.isFetchingNextPage}
        totalCount={pagedTotal(events.data)}
        onRowActivate={(event) => setSelected(event)}
        selectedRowId={selected?.id ?? null}
        empty={{
          icon: ScrollText,
          title: hasFilters ? t('audit.empty.filteredTitle') : t('audit.empty.title'),
          description: hasFilters ? t('audit.empty.filteredDescription') : t('audit.empty.description'),
        }}
      />
      <AuditEventDrawer
        event={selected}
        onClose={() => setSelected(null)}
        onFilter={(next) => {
          setFilters(next)
          setSelected(null)
        }}
      />
    </div>
  )
}

type ToolbarProps = {
  params: URLSearchParams
  hasFilters: boolean
  setFilters: (next: Partial<Record<(typeof AUDIT_FILTER_KEYS)[number], string | null>>) => void
}

function AuditToolbar({ params, hasFilters, setFilters }: ToolbarProps) {
  const [action, setAction] = useState(params.get('action') ?? '')
  const entityType = params.get('entityType')
  const entityId = params.get('entityId')
  const submit = (event: FormEvent) => {
    event.preventDefault()
    setFilters({ action: action.trim() || null })
  }
  return (
    <div className="mb-3 flex flex-wrap items-center gap-2">
      <ToggleGroup
        type="single"
        variant="outline"
        size="sm"
        spacing={0}
        value={params.get('actorKind') ?? 'all'}
        onValueChange={(value) => setFilters({ actorKind: value && value !== 'all' ? value : null })}
        aria-label={t('audit.filter.actor')}
      >
        <ToggleGroupItem value="all" className="px-2.5 text-xs">
          {t('audit.actor.all')}
        </ToggleGroupItem>
        {ACTOR_KINDS.map((kind) => (
          <ToggleGroupItem key={kind} value={kind} className="px-2.5 text-xs">
            {t(`audit.actor.${kind}`)}
          </ToggleGroupItem>
        ))}
      </ToggleGroup>
      <form onSubmit={submit} role="search">
        <Input
          value={action}
          onChange={(event) => setAction(event.target.value)}
          onBlur={() => setFilters({ action: action.trim() || null })}
          placeholder={t('audit.filter.actionPlaceholder')}
          aria-label={t('audit.filter.action')}
          className="h-7 w-56 font-mono text-xs"
          data-testid="audit-action-filter"
        />
      </form>
      {entityType || entityId ? (
        <span className="inline-flex h-7 items-center gap-1 rounded-md border border-line-strong bg-surface ps-2 pe-0.5 text-xs text-ink-2" data-testid="audit-entity-filter">
          <Filter aria-hidden className="size-3.5" />
          {t('audit.filter.entity', { type: entityType ?? '', id: entityId ? entityRef(entityId) : '' })}
          <Button variant="ghost" size="icon-xs" aria-label={t('audit.filter.clear')} onClick={() => setFilters({ entityType: null, entityId: null })}>
            <X aria-hidden />
          </Button>
        </span>
      ) : null}
      {hasFilters ? (
        <Button
          variant="ghost"
          size="sm"
          onClick={() => {
            setAction('')
            setFilters({ actorKind: null, action: null, entityType: null, entityId: null })
          }}
        >
          {t('audit.filter.clear')}
        </Button>
      ) : null}
    </div>
  )
}

/** "Verify chain": every audit row carries the hash of the one before it; the server recomputes the whole chain. */
function AuditChain() {
  const verify = useMutation({ mutationFn: verifyAuditChain })
  const chain = verify.data
  return (
    <div className="panel mb-3 flex flex-wrap items-center gap-x-5 gap-y-1 px-3 py-2 text-[13px]">
      <span className="text-ink-2">{t('audit.chain.explain')}</span>
      <Button variant="outline" size="sm" disabled={verify.isPending} onClick={() => verify.mutate()} data-testid="audit-chain-verify">
        {t('audit.chain.verify')}
      </Button>
      {verify.error ? <span role="alert">{t('audit.chain.failed')}</span> : null}
      {chain ? (
        <span role="status" className="flex flex-wrap gap-x-5">
          <span className="font-medium" data-testid="audit-chain-intact" data-state={String(chain.intact)}>
            {chain.intact ? t('audit.chain.intact') : t('audit.chain.broken', { seq: chain.firstBrokenSeq ?? 0 })}
          </span>
          <span>
            {t('audit.chain.through')} <span className="tabular-nums" data-testid="audit-chain-verified-through">{chain.verifiedThroughSeq ?? 0}</span>
          </span>
          <span data-testid="audit-chain-lag">{t('audit.chain.lag', { seconds: chain.lagSeconds ?? 0, count: chain.unchainedCount ?? 0 })}</span>
        </span>
      ) : null}
    </div>
  )
}

type DrawerProps = {
  event: AuditEvent | null
  onClose: () => void
  onFilter: (filters: Partial<Record<(typeof AUDIT_FILTER_KEYS)[number], string>>) => void
}

function AuditEventDrawer({ event, onClose, onFilter }: DrawerProps) {
  return (
    <Drawer
      open={event !== null}
      onOpenChange={(open) => !open && onClose()}
      eyebrow={t('audit.detail.eyebrow')}
      title={event ? <span className="code-id text-[15px]">{event.action}</span> : ''}
      description={event?.summary ?? t('audit.detail.noSummary')}
      data-testid="audit-event-drawer"
    >
      {event ? (
        <div className="space-y-5">
          <KeyValue
            layout="inline"
            items={[
              { label: t('audit.detail.when'), value: event.at ? formatDateTime(event.at, { seconds: true }) : '—', numeric: true },
              { label: t('audit.detail.actor'), value: `${actorKindLabel(event.actorKind)} · ${actorLabel(event)}` },
              { label: t('audit.detail.entity'), value: `${event.entityType} ${event.entityId}`, mono: true },
              { label: t('audit.detail.id'), value: event.id, mono: true },
            ]}
          />
          <div className="flex flex-wrap gap-2">
            <Button size="sm" variant="outline" onClick={() => event.action && onFilter({ action: event.action })}>
              <Filter aria-hidden />
              {t('audit.detail.sameAction')}
            </Button>
            <Button size="sm" variant="outline" onClick={() => event.entityType && event.entityId && onFilter({ entityType: event.entityType, entityId: event.entityId })}>
              <Filter aria-hidden />
              {t('audit.detail.entityHistory', { type: event.entityType ?? '' })}
            </Button>
          </div>
          <section className="space-y-1.5">
            <h3 className="eyebrow">{t('audit.detail.data')}</h3>
            <pre className="overflow-x-auto rounded-md border border-line bg-subtle p-3 font-mono text-[11px] leading-relaxed text-ink-2" dir="ltr">
              {JSON.stringify(event.data ?? {}, null, 2)}
            </pre>
          </section>
        </div>
      ) : null}
    </Drawer>
  )
}
