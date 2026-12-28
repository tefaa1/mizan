import { useQuery } from '@tanstack/react-query'
import { Bot, Sparkles } from 'lucide-react'
import type { ReactNode } from 'react'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { CodeId } from '@/components/kit/CodeId'
import { Money } from '@/components/kit/Money'
import { Rejected } from '@/components/kit'
import { Button } from '@/components/ui/button'
import { Spinner } from '@/components/ui/spinner'
import { AiBadge, AiControl } from '@/features/ai/public'
import { t, tOr } from '@/i18n'
import { type AiSuggestion, approvalRequestQuery, type BankLineDto } from './api'
import { aiReasonLabel, SUGGEST_BATCH_MAX } from './statuses'
import { markQuotes } from './workbench-model'

/** The Leftovers toolbar: how many are chosen and the one AI button. Nothing when AI is off for the workspace. */
export function SuggestBar({ count, pending, onSuggest }: { count: number; pending: boolean; onSuggest: () => void }) {
  return (
    <AiControl feature="matchSuggest" className="panel mb-3 px-3 py-2">
      {({ disabled }) => (
        <div className="flex flex-wrap items-center gap-3">
          <Button
            type="button"
            size="sm"
            variant="outline"
            data-testid="banking-ai-suggest-button"
            disabled={disabled || count === 0 || count > SUGGEST_BATCH_MAX || pending}
            aria-busy={pending || undefined}
            onClick={onSuggest}
          >
            {pending ? <Spinner /> : <Sparkles aria-hidden />}
            {t('banking.ai.suggest')}
          </Button>
          <span className="text-[13px] text-ink-3">{t('banking.ai.selected', { count, max: SUGGEST_BATCH_MAX })}</span>
        </div>
      )}
    </AiControl>
  )
}

/** The latest AI result of one bank line. A superseded one is a record: greyed, and not an AI control. */
export function SuggestionRow({ line, onTrace }: { line: BankLineDto; onTrace: (correlationId: string) => void }) {
  const suggestion = line.aiSuggestion
  if (!suggestion) return null
  const row = <SuggestionBody line={line} suggestion={suggestion} onTrace={onTrace} />
  return suggestion.state === 'SUPERSEDED' ? row : <AiControl feature="matchSuggest">{row}</AiControl>
}

function SuggestionBody({ line, suggestion, onTrace }: { line: BankLineDto; suggestion: AiSuggestion; onTrace: (correlationId: string) => void }) {
  const record = suggestion.state === 'SUPERSEDED'
  const quotes = suggestion.evidence ?? []
  return (
    <div
      data-testid="banking-ai-suggestion"
      data-state={suggestion.state.toLowerCase()}
      className={record ? 'grid gap-1 px-3 pb-2 text-xs text-ink-3 opacity-70' : 'grid gap-1 px-3 pb-2 text-xs text-ink-2'}
    >
      <div className="flex flex-wrap items-center gap-2">
        <span className="font-medium">{t(`banking.ai.state.${suggestion.state}`)}</span>
        <AiBadge badge={suggestion.badge} provenance={suggestion.provenance ?? undefined} />
        {record ? null : (
          <button
            type="button"
            data-testid="banking-ai-trace-link"
            className="text-money underline-offset-2 hover:underline focus-visible:ring-2 focus-visible:ring-ring/40"
            onClick={() => onTrace(suggestion.correlationId)}
          >
            {t('banking.ai.trace')}
          </button>
        )}
      </div>
      {suggestion.state === 'VALID' && quotes.length > 0 ? <Evidence narration={line.narration ?? ''} quotes={quotes} /> : null}
      {suggestion.explanation ? <Explanation suggestion={suggestion} /> : null}
      {suggestion.state === 'REJECTED' ? (
        <p data-testid="banking-ai-rejection" data-reason={suggestion.reason}>
          {aiReasonLabel(suggestion.reason ?? '', suggestion.reasonParams ?? {})}
        </p>
      ) : null}
      {suggestion.state === 'FALLBACK' ? <p>{t('banking.ai.fallback')}</p> : null}
    </div>
  )
}

function Evidence({ narration, quotes }: { narration: string; quotes: NonNullable<AiSuggestion['evidence']> }) {
  return (
    <bdi dir="auto" data-testid="banking-ai-evidence" className="text-[13px]">
      {markQuotes(narration, quotes).map((part, index) =>
        part.marked ? (
          <mark key={index} className="rounded-sm bg-caution/25 px-0.5 text-ink">
            {part.text}
          </mark>
        ) : (
          <span key={index}>{part.text}</span>
        ),
      )}
    </bdi>
  )
}

/** What the suggestion claims, in Java's numbers; struck through when a validator refused it. */
function Explanation({ suggestion }: { suggestion: AiSuggestion }) {
  const explanation = suggestion.explanation
  if (!explanation) return null
  const { currency } = explanation
  const wrap = (children: ReactNode) =>
    suggestion.state === 'REJECTED' ? <Rejected data-testid="banking-ai-explanation">{children}</Rejected> : <span data-testid="banking-ai-explanation">{children}</span>
  return wrap(
    <>
      {tOr(`banking.ai.type.${explanation.template}`, explanation.template)}:{' '}
      {explanation.items.map((item, index) => (
        <span key={item.statementRef}>
          {index > 0 ? ' + ' : ''}
          <CodeId className="text-xs" value={item.statementRef} />
          {item.periodStart && item.periodEnd ? (
            <>
              {' ('}
              <BusinessDate value={item.periodStart} format="short" />–<BusinessDate value={item.periodEnd} format="short" />)
            </>
          ) : null}{' '}
          <Money minor={item.openMinor} currency={currency} />
        </span>
      ))}
      {' · '}
      {t('banking.ai.difference')} <Money minor={explanation.differenceMinor} currency={currency} />
    </>,
  )
}

/** On a proposal a checker decides: who asked the AI for it. A record, so it stays visible in every mode. */
export function AiProposalChip({ approvalRequestId }: { approvalRequestId?: string }) {
  const request = useQuery({ ...approvalRequestQuery(approvalRequestId ?? ''), enabled: Boolean(approvalRequestId) })
  const name = request.data?.makerName
  return (
    <span
      data-testid="banking-ai-proposal-chip"
      className="inline-flex items-center gap-1 rounded border border-dashed border-ink-3 px-1.5 py-0.5 text-[11px] text-ink-2"
    >
      <Bot aria-hidden className="size-3" />
      {name ? t('banking.ai.requestedBy', { name }) : t('banking.ai.chip')}
    </span>
  )
}
