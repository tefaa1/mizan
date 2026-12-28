import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Download, Inbox, Mail, Plug, RotateCcw, Send } from 'lucide-react'
import { useState } from 'react'
import { useSearchParams } from 'react-router'
import { toast } from 'sonner'
import { BidiText } from '@/components/kit/BidiText'
import { CodeId } from '@/components/kit/CodeId'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { Drawer } from '@/components/kit/Drawer'
import { EmptyState } from '@/components/kit/EmptyState'
import { KeyValue } from '@/components/kit/KeyValue'
import { Num } from '@/components/kit/Num'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { defineStatuses, statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { TimeAgo } from '@/components/kit/TimeAgo'
import { Button } from '@/components/ui/button'
import { Spinner } from '@/components/ui/spinner'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs'
import { NativeSelect } from '@/features/intake/ui'
import {
  connectorSampleQuery,
  emailSourceQuery,
  INBOX_STATUSES,
  type InboxEntry,
  inboxQuery,
  integrationsKeys,
  outboxQuery,
  type OutboxEmail,
  REPLAYABLE,
  replayDelivery,
  sendMockOrder,
} from '@/features/integrations/api'
import { attachmentOf, type ConnectorCard, connectorsOf, parseEml } from '@/features/integrations/model'
import { t, tOr } from '@/i18n'
import { buildUrl, toProblemError } from '@/lib/api'
import { formatDateTime } from '@/lib/format'
import { flattenPages } from '@/lib/query'

const INBOX_STATUS = defineStatuses({
  RECEIVED: { tone: 'progress', label: 'integrations.status.RECEIVED' },
  PROCESSED: { tone: 'positive', label: 'integrations.status.PROCESSED' },
  FAILED: { tone: 'negative', label: 'integrations.status.FAILED' },
  DUPLICATE: { tone: 'neutral', label: 'integrations.status.DUPLICATE' },
})

const OUTBOX_STATUS = defineStatuses({
  QUEUED: { tone: 'progress', label: 'integrations.outbox.status.QUEUED' },
  SENT: { tone: 'positive', label: 'integrations.outbox.status.SENT' },
  FAILED: { tone: 'negative', label: 'integrations.outbox.status.FAILED' },
})

function kindLabel(kind: string | undefined) {
  return kind ? tOr(`integrations.kind.${kind}`, kind) : '—'
}

/** Screen 26 (PRODUCT 6 and 10.4): mock connectors, the webhook inbox with replay, and the simulated e-mail outbox. */
export function IntegrationsPage() {
  const [params, setParams] = useSearchParams()
  const tab = params.get('tab') === 'outbox' ? 'outbox' : 'inbox'
  const setParam = (key: string, value: string) => {
    const next = new URLSearchParams(params)
    if (value) next.set(key, value)
    else next.delete(key)
    setParams(next, { replace: true })
  }
  const connectors = useInfiniteQuery(connectorSampleQuery())
  const cards = connectorsOf(flattenPages(connectors.data))

  return (
    <div className="flex flex-col gap-4">
      <PageHeader title={t('integrations.integrations.title')} description={t('integrations.integrations.summary')} />
      <Connectors
        cards={cards}
        loading={connectors.isPending}
        error={connectors.error}
        onRetry={() => void connectors.refetch()}
        onShowDeliveries={(id) => {
          const next = new URLSearchParams(params)
          next.delete('tab')
          next.set('connector', id)
          setParams(next, { replace: true })
        }}
      />
      <Tabs value={tab} onValueChange={(value) => setParam('tab', value === 'inbox' ? '' : value)}>
        <TabsList>
          <TabsTrigger value="inbox" data-testid="integrations-tab-inbox">
            <Inbox aria-hidden /> {t('integrations.tab.inbox')}
          </TabsTrigger>
          <TabsTrigger value="outbox" data-testid="integrations-tab-outbox">
            <Mail aria-hidden /> {t('integrations.tab.outbox')}
          </TabsTrigger>
        </TabsList>
        <TabsContent value="inbox" className="pt-3">
          <WebhookInbox cards={cards} status={params.get('status') ?? ''} connector={params.get('connector') ?? ''} setParam={setParam} />
        </TabsContent>
        <TabsContent value="outbox" className="pt-3">
          <EmailOutbox />
        </TabsContent>
      </Tabs>
    </div>
  )
}

function Connectors({ cards, loading, error, onRetry, onShowDeliveries }: { cards: ConnectorCard[]; loading: boolean; error: unknown; onRetry: () => void; onShowDeliveries: (id: string) => void }) {
  const queryClient = useQueryClient()
  const send = useMutation({
    mutationFn: (connectorId: string) => sendMockOrder(connectorId),
    onSuccess: () => {
      toast.success(t('integrations.connectors.sent'))
      void queryClient.invalidateQueries({ queryKey: integrationsKeys.all })
    },
    onError: (failure) => {
      const problem = toProblemError(failure)
      toast.error(problem.title, { description: problem.detail })
    },
  })
  return (
    <section aria-labelledby="integrations-connectors-title" className="flex flex-col gap-2" data-testid="integrations-connectors">
      <div>
        <h2 id="integrations-connectors-title" className="text-base font-semibold">
          {t('integrations.connectors.title')}
        </h2>
        <p className="max-w-3xl text-sm text-ink-3">{t('integrations.connectors.hint')}</p>
      </div>
      {loading ? (
        <p className="flex items-center gap-2 text-sm text-ink-2" role="status">
          <Spinner />
        </p>
      ) : error ? (
        <ProblemAlert error={error} onRetry={onRetry} />
      ) : cards.length === 0 ? (
        <EmptyState icon={Plug} title={t('integrations.connectors.empty')} description={t('integrations.connectors.emptyHint')} />
      ) : (
        <ul className="grid gap-3 sm:grid-cols-2 xl:grid-cols-3">
          {cards.map((card) => (
            <li key={card.id} className="panel flex flex-col gap-2 p-3" data-testid={`integrations-connector-${card.id}`} data-kind={card.kind}>
              <div className="flex flex-wrap items-center gap-2">
                <Plug aria-hidden className="size-4 text-ink-3" />
                <BidiText className="font-medium">{card.name}</BidiText>
                <span className="rounded-sm border border-line-strong px-1.5 text-[11px] font-medium text-ink-2" data-testid={`integrations-connector-mock-${card.id}`}>
                  {t('integrations.connectors.mock')}
                </span>
              </div>
              <p className="flex flex-wrap gap-x-3 text-xs text-ink-3">
                <span>{kindLabel(card.kind)}</span>
                <span className="font-mono">{card.code}</span>
              </p>
              <p className="flex flex-wrap items-center gap-x-3 text-xs text-ink-2">
                <span>{t('integrations.connectors.deliveries', { count: card.deliveries })}</span>
                {card.failed > 0 ? <StatusChip tone="negative" label={t('integrations.connectors.failed', { count: card.failed })} state="FAILED" /> : null}
                <span>
                  {t('integrations.connectors.last')} <TimeAgo value={card.lastReceivedAt} />
                </span>
              </p>
              <div className="mt-auto flex flex-wrap gap-2">
                <Button variant="outline" size="sm" onClick={() => onShowDeliveries(card.id)}>
                  {t('integrations.connectors.showDeliveries')}
                </Button>
                {card.kind === 'SHOPIFY_MOCK' ? (
                  <Button variant="outline" size="sm" disabled={send.isPending} onClick={() => send.mutate(card.id)} data-testid={`integrations-send-order-${card.id}`}>
                    <Send aria-hidden /> {t('integrations.connectors.sendOrder')}
                  </Button>
                ) : null}
              </div>
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}

function WebhookInbox({ cards, status, connector, setParam }: { cards: ConnectorCard[]; status: string; connector: string; setParam: (key: string, value: string) => void }) {
  const queryClient = useQueryClient()
  const inbox = useInfiniteQuery(inboxQuery({ status: status || undefined, connectorId: connector || undefined }))
  const [openId, setOpenId] = useState<string | null>(null)
  const rows = flattenPages(inbox.data)
  const open = rows.find((entry) => entry.id === openId)
  const replay = useMutation({
    mutationFn: (entry: InboxEntry) => replayDelivery(entry.id!),
    onSuccess: (_result, entry) => {
      toast.success(t('integrations.inbox.replayed', { event: entry.providerEventId ?? '' }))
      void queryClient.invalidateQueries({ queryKey: integrationsKeys.all })
    },
    onError: (failure) => {
      const problem = toProblemError(failure)
      toast.error(problem.title, { description: problem.detail })
    },
  })

  const replayButton = (entry: InboxEntry, size: 'sm' | 'xs' = 'xs') => {
    const allowed = REPLAYABLE.has(entry.status ?? '')
    return (
      <Button
        variant="outline"
        size={size}
        disabled={!allowed || (replay.isPending && replay.variables?.id === entry.id)}
        title={allowed ? undefined : t('integrations.inbox.notReplayable')}
        aria-label={t('integrations.inbox.replayLabel', { event: entry.providerEventId ?? '' })}
        onClick={(event) => {
          event.stopPropagation()
          replay.mutate(entry)
        }}
        data-testid={`integrations-replay-${entry.id}`}
      >
        <RotateCcw aria-hidden /> {t('integrations.inbox.replay')}
      </Button>
    )
  }

  const columns: DataTableColumn<InboxEntry>[] = [
    { id: 'received', header: t('integrations.inbox.col.received'), width: 170, cell: (entry) => <span className="text-xs">{formatDateTime(entry.receivedAt, { seconds: true })}</span> },
    { id: 'connector', header: t('integrations.inbox.col.connector'), minWidth: 150, cell: (entry) => <BidiText className="truncate">{entry.connectorName ?? entry.connectorCode ?? '—'}</BidiText> },
    { id: 'topic', header: t('integrations.inbox.col.topic'), width: 170, cell: (entry) => <span className="font-mono text-xs">{entry.topic}</span> },
    { id: 'event', header: t('integrations.inbox.col.event'), width: 200, cell: (entry) => (entry.providerEventId ? <CodeId value={entry.providerEventId} /> : '—') },
    { id: 'status', header: t('integrations.inbox.col.status'), width: 130, cell: (entry) => <StatusChip {...statusChipProps(INBOX_STATUS, entry.status)} data-testid={`integrations-status-${entry.id}`} /> },
    { id: 'attempts', header: t('integrations.inbox.col.attempts'), width: 90, numeric: true, cell: (entry) => <Num value={entry.attempts ?? 0} /> },
    { id: 'actions', header: t('integrations.inbox.col.actions'), width: 120, cell: (entry) => replayButton(entry) },
  ]

  return (
    <div className="flex flex-col gap-3">
      <div className="flex flex-wrap items-end gap-3" role="search">
        <label className="flex w-44 flex-col gap-1 text-xs font-medium text-ink-2">
          {t('integrations.inbox.filter.status')}
          <NativeSelect value={status} onChange={(event) => setParam('status', event.target.value)} data-testid="integrations-filter-status">
            <option value="">{t('integrations.inbox.filter.all')}</option>
            {INBOX_STATUSES.map((code) => (
              <option key={code} value={code}>
                {t(INBOX_STATUS[code].label)}
              </option>
            ))}
          </NativeSelect>
        </label>
        <label className="flex w-56 flex-col gap-1 text-xs font-medium text-ink-2">
          {t('integrations.inbox.filter.connector')}
          <NativeSelect value={connector} onChange={(event) => setParam('connector', event.target.value)} data-testid="integrations-filter-connector">
            <option value="">{t('integrations.inbox.filter.all')}</option>
            {cards.map((card) => (
              <option key={card.id} value={card.id}>
                {card.name}
              </option>
            ))}
          </NativeSelect>
        </label>
      </div>
      <DataTable
        label={t('integrations.inbox.label')}
        columns={columns}
        rows={rows}
        getRowId={(entry) => entry.id ?? ''}
        rowTestId={(entry) => `integrations-inbox-${entry.id}`}
        loading={inbox.isPending}
        error={inbox.error}
        onRetry={() => void inbox.refetch()}
        hasMore={inbox.hasNextPage}
        onLoadMore={() => void inbox.fetchNextPage()}
        loadingMore={inbox.isFetchingNextPage}
        onRowActivate={(entry) => setOpenId(entry.id ?? null)}
        selectedRowId={openId}
        empty={{ title: t('integrations.inbox.empty'), description: t('integrations.inbox.emptyHint'), icon: Inbox }}
        data-testid="integrations-inbox"
      />
      <Drawer
        open={Boolean(open)}
        onOpenChange={(next) => !next && setOpenId(null)}
        eyebrow={t('integrations.inbox.detail')}
        title={open?.topic ?? ''}
        size="lg"
        footer={open ? replayButton(open, 'sm') : null}
        data-testid="integrations-delivery"
      >
        {open ? (
          <div className="flex flex-col gap-4">
            <div className="flex items-center gap-2">
              <StatusChip {...statusChipProps(INBOX_STATUS, open.status)} size="md" />
            </div>
            <KeyValue
              items={[
                { label: t('integrations.inbox.col.connector'), value: `${open.connectorName ?? open.connectorCode ?? '—'} · ${kindLabel(open.connectorKind)}` },
                { label: t('integrations.inbox.col.event'), value: open.providerEventId ? <CodeId value={open.providerEventId} /> : '—' },
                { label: t('integrations.inbox.col.received'), value: formatDateTime(open.receivedAt, { seconds: true }) },
                { label: t('integrations.inbox.processedAt'), value: open.processedAt ? formatDateTime(open.processedAt, { seconds: true }) : '—' },
                { label: t('integrations.inbox.signature'), value: open.signatureOk === false ? t('integrations.inbox.signatureBad') : t('integrations.inbox.signatureOk') },
                { label: t('integrations.inbox.col.attempts'), value: <Num value={open.attempts ?? 0} /> },
              ]}
            />
            {open.lastError ? (
              <div className="rounded-md border border-negative/40 bg-negative/5 p-2 text-sm" role="note">
                <p className="font-medium">{t('integrations.inbox.lastError')}</p>
                <p className="font-mono text-xs break-words">{open.lastError}</p>
              </div>
            ) : null}
            <section className="flex flex-col gap-1">
              <h3 className="text-sm font-semibold">{t('integrations.inbox.payload')}</h3>
              {open.payload === undefined || open.payload === null ? (
                <p className="text-sm text-ink-3">{t('integrations.inbox.payloadRedacted')}</p>
              ) : (
                <pre dir="ltr" className="max-h-96 overflow-auto rounded-md border border-line bg-surface-2 p-2 font-mono text-xs" data-testid="integrations-payload" tabIndex={0}>
                  {JSON.stringify(open.payload, null, 2)}
                </pre>
              )}
            </section>
          </div>
        ) : null}
      </Drawer>
    </div>
  )
}

function EmailOutbox() {
  const outbox = useInfiniteQuery(outboxQuery())
  const rows = flattenPages(outbox.data)
  const [openKey, setOpenKey] = useState<string | null>(null)
  const keyOf = (email: OutboxEmail) => email.documentId ?? `${email.queuedAt ?? email.createdAt}-${email.subject}`
  const open = rows.find((email) => keyOf(email) === openKey)
  const columns: DataTableColumn<OutboxEmail>[] = [
    { id: 'queued', header: t('integrations.outbox.col.queued'), width: 170, cell: (email) => <span className="text-xs">{formatDateTime(email.queuedAt ?? email.createdAt)}</span> },
    { id: 'subject', header: t('integrations.outbox.col.subject'), minWidth: 240, cell: (email) => <BidiText className="truncate font-medium">{email.subject ?? '—'}</BidiText> },
    { id: 'to', header: t('integrations.outbox.col.to'), minWidth: 180, cell: (email) => <span className="truncate text-xs">{(email.to ?? []).join(', ')}</span> },
    { id: 'attachments', header: t('integrations.outbox.col.attachments'), width: 110, numeric: true, cell: (email) => <Num value={email.attachments?.length ?? 0} /> },
    { id: 'status', header: t('integrations.outbox.col.status'), width: 160, cell: (email) => <StatusChip {...statusChipProps(OUTBOX_STATUS, email.status)} /> },
  ]
  return (
    <div className="flex flex-col gap-3">
      <p className="text-sm text-ink-3">{t('integrations.outbox.hint')}</p>
      <DataTable
        label={t('integrations.outbox.label')}
        columns={columns}
        rows={rows}
        getRowId={keyOf}
        rowTestId={(email) => `integrations-email-${keyOf(email)}`}
        loading={outbox.isPending}
        error={outbox.error}
        onRetry={() => void outbox.refetch()}
        hasMore={outbox.hasNextPage}
        onLoadMore={() => void outbox.fetchNextPage()}
        loadingMore={outbox.isFetchingNextPage}
        onRowActivate={(email) => setOpenKey(keyOf(email))}
        selectedRowId={openKey}
        empty={{ title: t('integrations.outbox.empty'), description: t('integrations.outbox.emptyHint'), icon: Mail }}
        data-testid="integrations-outbox"
      />
      <Drawer open={Boolean(open)} onOpenChange={(next) => !next && setOpenKey(null)} eyebrow={t('integrations.outbox.viewer')} title={open?.subject ?? ''} size="lg" data-testid="integrations-email-viewer">
        {open ? <EmailViewer email={open} /> : null}
      </Drawer>
    </div>
  )
}

function EmailViewer({ email }: { email: OutboxEmail }) {
  const source = useQuery({ ...emailSourceQuery(email.documentId ?? ''), enabled: Boolean(email.documentId) })
  const parsed = typeof source.data === 'string' ? parseEml(source.data) : null
  return (
    <div className="flex flex-col gap-4">
      <div className="flex items-center gap-2">
        <StatusChip {...statusChipProps(OUTBOX_STATUS, email.status)} size="md" />
      </div>
      <KeyValue
        items={[
          { label: t('integrations.outbox.to'), value: (email.to ?? []).join(', ') || '—' },
          { label: t('integrations.outbox.sentAt'), value: email.sentAt ? formatDateTime(email.sentAt) : '—' },
          { label: t('integrations.outbox.subjectRecord'), value: email.subjectType ? `${email.subjectType}` : '—' },
        ]}
      />
      <section className="flex flex-col gap-1">
        <h3 className="text-sm font-semibold">{t('integrations.outbox.attachments')}</h3>
        {(email.attachments ?? []).length === 0 ? (
          <p className="text-sm text-ink-3">{t('integrations.outbox.noAttachments')}</p>
        ) : (
          <ul className="flex flex-col gap-1 text-sm" data-testid="integrations-email-attachments">
            {(email.attachments ?? []).map((value, index) => {
              const attachment = attachmentOf(value)
              return (
                <li key={`${attachment.name}-${index}`}>
                  {attachment.documentId ? (
                    <a href={buildUrl(`/api/documents/${attachment.documentId}/content`)} className="underline" download>
                      {attachment.name}
                    </a>
                  ) : (
                    <BidiText>{attachment.name}</BidiText>
                  )}
                </li>
              )
            })}
          </ul>
        )}
      </section>
      <section className="flex flex-col gap-1">
        <div className="flex items-center justify-between gap-2">
          <h3 className="text-sm font-semibold">{t('integrations.outbox.body')}</h3>
          {email.documentId ? (
            <Button asChild variant="outline" size="sm">
              <a href={buildUrl(`/api/documents/${email.documentId}/content`)} download data-testid="integrations-email-download">
                <Download aria-hidden /> {t('integrations.outbox.download')}
              </a>
            </Button>
          ) : null}
        </div>
        {!email.documentId ? (
          <p className="text-sm text-ink-3">{t('integrations.outbox.noDocument')}</p>
        ) : source.isPending ? (
          <p className="flex items-center gap-2 text-sm text-ink-2" role="status">
            <Spinner /> {t('integrations.outbox.loading')}
          </p>
        ) : source.error ? (
          <ProblemAlert error={source.error} onRetry={() => void source.refetch()} />
        ) : parsed ? (
          <div dir="auto" className="rounded-md border border-line p-3 text-sm whitespace-pre-wrap" data-testid="integrations-email-body">
            {parsed.body}
          </div>
        ) : null}
      </section>
    </div>
  )
}
