import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Bot, CircleAlert, ListTree } from 'lucide-react'
import { toast } from 'sonner'
import { Button } from '@/components/ui/button'
import { Spinner } from '@/components/ui/spinner'
import { AiBadge, AiControl, costLabel, traceQuery } from '@/features/ai/public'
import { useSession } from '@/features/auth/session'
import { draftReason, isDrafting } from '@/features/intake/ai-draft'
import { codeLabel } from '@/features/intake/statuses'
import { type AiDraft, draftTemplate, type FileDetail, intakeKeys, type MappingPreview } from '@/features/intake/api'
import { t } from '@/i18n'
import { toProblemError } from '@/lib/api'

/** The AI controls of screen 8: ask for a draft, follow it, and what came of it. The manual mapper never depends on it. */
export function AiDraftPanel({ detail, preview, summarySheet, onTrace }: { detail: FileDetail; preview: MappingPreview | undefined; summarySheet: string; onTrace: (correlationId: string) => void }) {
  const file = detail.file!
  const draft = detail.aiDraft
  const session = useSession()
  const queryClient = useQueryClient()
  const ask = useMutation({
    mutationFn: () => draftTemplate(file.id ?? ''),
    onSuccess: (accepted) => {
      onTrace(accepted.correlationId)
      void queryClient.invalidateQueries({ queryKey: intakeKeys.file(file.id ?? '') })
    },
    onError: (error) => toast.error(toProblemError(error).title, { description: toProblemError(error).detail }),
  })
  const drafting = ask.isPending || isDrafting(draft)
  const canAsk = file.state === 'NEEDS_MAPPING' && session.can('templates:author') && draft?.state !== 'DRAFTED' && (draft?.attempts ?? 0) < 3

  return (
    <AiControl feature="templateDraft">
      <div className="flex flex-col gap-2">
        {canAsk || drafting ? (
          <div className="flex flex-wrap items-center gap-3">
            <Button size="sm" variant="outline" onClick={() => ask.mutate()} disabled={drafting} data-testid="intake-ai-draft-button">
              {drafting ? <Spinner /> : <Bot aria-hidden />}
              {t(drafting ? 'intake.ai.drafting' : 'intake.ai.draft')}
            </Button>
            <span className="text-xs text-ink-3">{t('intake.ai.hint')}</span>
            {drafting && draft ? <TraceLink onClick={() => onTrace(draft.correlationId)} /> : null}
          </div>
        ) : null}
        {draft?.state === 'FAILED' ? (
          <div role="status" data-testid="intake-ai-draft-failed" data-reason={draft.failure ?? undefined} className="flex items-start gap-2 rounded-md border border-caution px-4 py-3 text-sm">
            <CircleAlert aria-hidden className="mt-0.5 size-4 shrink-0 text-caution" />
            <div className="min-w-0 flex-1">
              <p className="font-medium">{t('intake.ai.failed')}</p>
              <p className="text-ink-2">{draftReason(draft.failure)}</p>
            </div>
            <TraceLink onClick={() => onTrace(draft.correlationId)} />
          </div>
        ) : null}
        {draft?.state === 'DRAFTED' ? <Proposal draft={draft} preview={preview} summarySheet={summarySheet} onTrace={onTrace} /> : null}
      </div>
    </AiControl>
  )
}

function Proposal({ draft, preview, summarySheet, onTrace }: { draft: AiDraft; preview: MappingPreview | undefined; summarySheet: string; onTrace: (correlationId: string) => void }) {
  const trace = useQuery({ ...traceQuery(draft.correlationId), retry: false, meta: { silentError: true } })
  const calls = trace.data?.items ?? []
  const last = calls.at(-1)
  const billed = calls.filter((call) => call.billed)
  const cost =
    calls.length === 0 ? null : costLabel({ billed: billed.length > 0, costUsdMicros: calls.some((call) => call.costUsdMicros === null) ? null : calls.reduce((sum, call) => sum + (call.costUsdMicros ?? 0), 0) })
  const method = preview?.oracle?.method
  return (
    <div role="status" data-testid="intake-ai-proposal-banner" className="flex flex-wrap items-center gap-x-4 gap-y-2 rounded-md border border-dashed border-ink-3 px-4 py-3 text-sm">
      <div className="min-w-0 flex-1">
        <p className="font-medium">{t('intake.ai.proposed')}</p>
        <p className="text-xs text-ink-2">{t('intake.ai.proposedHint')}</p>
      </div>
      <AiBadge badge={last?.badge} provenance={last?.provenance ?? draft.provenance?.toLowerCase()} />
      {method ? (
        <span data-testid="intake-ai-oracle" data-method={method}>
          {t('intake.ai.acceptedBy', { oracle: method === 'SUMMARY_TOTALS' && summarySheet ? t('intake.ai.summarySheet', { sheet: summarySheet }) : codeLabel('oracleMethod', method) })}
        </span>
      ) : null}
      {cost ? (
        <span data-testid="intake-ai-cost" className="text-xs text-ink-2">
          {cost}
        </span>
      ) : null}
      <TraceLink onClick={() => onTrace(draft.correlationId)} />
    </div>
  )
}

function TraceLink({ onClick }: { onClick: () => void }) {
  return (
    <Button size="sm" variant="ghost" onClick={onClick} data-testid="intake-ai-trace-link">
      <ListTree aria-hidden />
      {t('intake.ai.trace')}
    </Button>
  )
}
