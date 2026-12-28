import { useQuery, useQueryClient } from '@tanstack/react-query'
import { Drawer, EmptyState, KeyValue, ProblemAlert, Rejected } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { useEventStream } from '@/hooks/useEventStream'
import { formatDateTime, t, tOr } from '@/i18n'
import { formatNumber, humanize } from '@/lib/format'
import { cn } from '@/lib/utils'
import { AiBadge } from './AiGate'
import { aiKeys, costLabel, traceQuery } from './api'
import type { AiCall, AiTraceEvent, AiTraceNotice } from './types'

export type AiTraceDrawerProps = {
  /** The run (`correlationId` of the 202 answer); null keeps the drawer closed. */
  correlationId: string | null
  onClose: () => void
  /** Words for the feature's reason keys (its own messages); falls back to the key in words. */
  reasonLabel?: (reason: string, params: Record<string, unknown>) => string | undefined
}

type LiveEvents = { 'ai.trace': AiTraceNotice }

/** The step-by-step trace of one AI run: what was sent (masked), what came back, and what Java's validators said. */
export function AiTraceDrawer({ correlationId, onClose, reasonLabel }: AiTraceDrawerProps) {
  return (
    <Drawer
      open={correlationId !== null}
      onOpenChange={(open) => !open && onClose()}
      size="lg"
      eyebrow={t('ai.trace.eyebrow')}
      title={t('ai.trace.title')}
      description={t('ai.trace.summary')}
      data-testid="ai-trace-drawer"
    >
      {correlationId ? <Trace correlationId={correlationId} reasonLabel={reasonLabel} /> : null}
    </Drawer>
  )
}

function Trace({ correlationId, reasonLabel }: { correlationId: string } & Pick<AiTraceDrawerProps, 'reasonLabel'>) {
  const queryClient = useQueryClient()
  // Right after the 202 the run has no event yet and the server answers 404 trace_not_found: that is "waiting"
  const query = useQuery({ ...traceQuery(correlationId), retry: false, meta: { silentError: true } })
  const refetch = () => void queryClient.invalidateQueries({ queryKey: aiKeys.trace(correlationId) })
  useEventStream<LiveEvents>(
    ['ai-trace'],
    {
      // the notice carries no text: the GET returns only what this user's entities may see
      'ai.trace': (notice) => {
        if (notice.correlationId === correlationId) refetch()
      },
    },
    { onOpen: refetch },
  )
  const notFound = query.error && 'status' in query.error && query.error.status === 404
  if (query.isPending) return <Skeleton className="h-40 w-full" />
  if (query.error && !notFound && !query.data) return <ProblemAlert error={query.error} onRetry={() => void query.refetch()} />
  const events = query.data?.trace?.events ?? []
  if (events.length === 0) return <EmptyState title={t('ai.trace.waiting')} />
  return (
    <div className="space-y-4">
      {(query.data?.items ?? []).map((call) => (
        <CallHeader key={call.id} call={call} />
      ))}
      <ol className="space-y-2" data-testid="ai-trace-events">
        {events.map((event) => (
          <TraceEvent key={event.seq} event={event} reasonLabel={reasonLabel} />
        ))}
      </ol>
    </div>
  )
}

function CallHeader({ call }: { call: AiCall }) {
  const { usage } = call
  return (
    <section className="panel space-y-3 p-3" data-testid="ai-trace-call" data-outcome={call.outcome}>
      <div className="flex flex-wrap items-center gap-2 text-[13px] font-medium">
        {t('ai.trace.turn', { useCase: tOr(`ai.useCase.${call.useCase}`, call.useCase), turn: call.turn })}
        <AiBadge badge={call.badge} provenance={call.provenance} />
        {call.fallback ? <FallbackChip /> : null}
        <span className="text-ink-3">{tOr(`ai.outcome.${call.outcome}`, humanize(call.outcome))}</span>
      </div>
      <KeyValue
        columns={3}
        items={[
          { label: t('ai.trace.provenance'), value: <span data-testid="ai-trace-provenance">{provenanceLine(call)}</span> },
          { label: t('ai.trace.requestedModel'), value: call.requestedModel, mono: true },
          { label: t('ai.trace.answeredModel'), value: call.answeredModel ?? t('ai.trace.noModel'), mono: call.answeredModel !== null },
          { label: t('ai.trace.effort'), value: call.effort },
          { label: t('ai.trace.prompt'), value: call.promptVersion, mono: true },
          { label: t('ai.trace.tokens'), value: tokensLabel(usage.inputTokens, usage.outputTokens) },
          { label: t('ai.trace.latency'), value: t('ai.trace.ms', { ms: call.latencyMs }) },
          { label: t('ai.trace.cost'), value: costLabel(call) },
        ]}
      />
    </section>
  )
}

export function FallbackChip() {
  return <span className="rounded border border-caution px-1.5 py-0.5 text-[11px] text-caution">{t('ai.trace.fallback')}</span>
}

function provenanceLine(call: AiCall): string {
  const words = tOr(`ai.provenance.${call.provenance}`, call.provenance)
  return call.fixtureSetVersion ? t('ai.trace.fixtureSet', { provenance: words, version: call.fixtureSetVersion }) : words
}

export function tokensLabel(input: number | null, output: number | null): string {
  return input === null || output === null ? t('ai.tokens.unknown') : t('ai.tokens.inOut', { input: formatNumber(input), output: formatNumber(output) })
}

/** What an event says in one line; the payload stays available below it. */
function headline(event: AiTraceEvent, reasonLabel: AiTraceDrawerProps['reasonLabel']): string | null {
  const { payload } = event
  const text = (key: string) => (typeof payload[key] === 'string' ? (payload[key] as string) : null)
  if (event.kind === 'REJECTED' || event.kind === 'FALLBACK_PATH') {
    const reason = text('reason')
    const params = (payload.params ?? {}) as Record<string, unknown>
    const words = reason ? (reasonLabel?.(reason, params) ?? tOr(`ai.reason.${reason}`, humanize(reason))) : null
    return [text('validator'), words, text('offendingValue')].filter(Boolean).join(' · ') || null
  }
  if (event.kind === 'VALIDATOR') return [text('name'), text('detail')].filter(Boolean).join(' · ') || null
  if (event.kind === 'STATE_TRANSITION') return `${text('from') ?? '—'} → ${text('to') ?? '—'}`
  if (event.kind === 'REFUSAL') return text('category')
  return text('summary') ?? text('promptVersion')
}

function TraceEvent({ event, reasonLabel }: { event: AiTraceEvent } & Pick<AiTraceDrawerProps, 'reasonLabel'>) {
  const rejected = event.kind === 'REJECTED' || (event.kind === 'VALIDATOR' && event.payload.passed === false)
  const caution = event.kind === 'FALLBACK_PATH' || event.kind === 'REFUSAL'
  const line = headline(event, reasonLabel)
  return (
    <li
      data-testid="ai-trace-event"
      data-kind={event.kind}
      data-rejected={rejected || undefined}
      className={cn('rounded-md border border-line px-3 py-2 text-[13px]', caution && 'border-caution')}
    >
      <div className="flex flex-wrap items-baseline gap-2">
        <span className="font-mono text-xs text-ink-3">{event.seq}</span>
        <span className={cn('font-medium', caution && 'text-caution')}>{tOr(`ai.kind.${event.kind}`, humanize(event.kind))}</span>
        <span className="text-xs text-ink-3">{tOr(`ai.actor.${event.actor}`, event.actor)}</span>
        <time className="ms-auto text-xs text-ink-3" dateTime={event.at}>
          {formatDateTime(event.at, { seconds: true })}
        </time>
      </div>
      {line ? (
        <p dir="auto" className="mt-1 break-words text-ink-2">
          {rejected ? <Rejected>{line}</Rejected> : line}
        </p>
      ) : null}
      <details className="mt-1">
        <summary className="cursor-pointer text-xs text-ink-3">{t('ai.trace.payload')}</summary>
        <pre tabIndex={0} dir="auto" className="mt-1 max-h-72 overflow-auto rounded bg-canvas p-2 text-xs whitespace-pre-wrap">
          {JSON.stringify(event.payload, null, 2)}
        </pre>
      </details>
    </li>
  )
}
