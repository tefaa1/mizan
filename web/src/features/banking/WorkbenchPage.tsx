import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { CircleSlash, FileText, Hand, Inbox, Split, ThumbsDown, ThumbsUp, TriangleAlert, Unlock } from 'lucide-react'
import { type KeyboardEvent, useMemo, useState } from 'react'
import { Link } from 'react-router'
import { toast } from 'sonner'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { CodeId } from '@/components/kit/CodeId'
import { ConfirmDialog } from '@/components/kit/ConfirmDialog'
import { ConnectorLines } from '@/components/kit/ConnectorLines'
import { EmptyState } from '@/components/kit/EmptyState'
import { KbdHint } from '@/components/kit/KbdHint'
import { KeyValue, type KeyValueItem } from '@/components/kit/KeyValue'
import { Money } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { Button } from '@/components/ui/button'
import { Checkbox } from '@/components/ui/checkbox'
import { Label } from '@/components/ui/label'
import { Progress } from '@/components/ui/progress'
import { Spinner } from '@/components/ui/spinner'
import { Textarea } from '@/components/ui/textarea'
import { ToggleGroup, ToggleGroupItem } from '@/components/ui/toggle-group'
import { Tooltip, TooltipContent, TooltipTrigger } from '@/components/ui/tooltip'
import { AiControl, AiTraceDrawer } from '@/features/ai/public'
import { useSession } from '@/features/auth/session'
import { useHotkeys } from '@/hooks/use-hotkeys'
import { useNow } from '@/hooks/use-now'
import { useEventStream } from '@/hooks/useEventStream'
import { formatNumber, t } from '@/i18n'
import { toProblemError } from '@/lib/api'
import { flattenPages } from '@/lib/query'
import { cn } from '@/lib/utils'
import { AiProposalChip, SuggestBar, SuggestionRow } from './AiSuggestions'
import {
  allMoneyAccountsQuery,
  type BankLineDto,
  bankingApi,
  bankingKeys,
  bankLinesQuery,
  candidatesQuery,
  journalPath,
  type MatchAlternativeDto,
  type MatchCandidateDto,
  type MatchGroupDto,
  matchEventQuery,
  matchGroupQuery,
} from './api'
import { SELECT_CLASS } from './ui'
import { actorLabel, aiReasonLabel, categoryLabel, GROUP_STATUS, LINE_FILTER_KEYS, LINE_FILTERS, LINE_STATUS, type LineFilter, strategyLabel, SUGGEST_BATCH_MAX } from './statuses'
import {
  allocatedOf,
  approveBlock,
  connectionsOf,
  holdsLease,
  itemKey,
  lineKey,
  planAllocations,
  reviewQueueOf,
  rightRowsOf,
  testIdQualifier,
} from './workbench-model'


/** `auto-match.progress` on the `matching` topic (docs/spec/banking.md 13); read leniently. */
type AutoMatchProgress = { moneyAccountId?: string; processed?: number; total?: number; matched?: number; proposed?: number; done?: boolean }

type MatchingEvents = {
  'auto-match.progress': AutoMatchProgress
  'match-queue.changed': unknown
  'bank-lines.changed': unknown
  'match-suggestions.changed': { correlationId?: string }
}

/** Moves focus between the buttons of a list with arrows, j / k, Home and End. */
function listKeys(event: KeyboardEvent<HTMLElement>) {
  const keys = ['ArrowDown', 'ArrowUp', 'j', 'k', 'Home', 'End']
  if (!keys.includes(event.key) || event.altKey || event.ctrlKey || event.metaKey) return
  const buttons = Array.from(event.currentTarget.querySelectorAll<HTMLElement>('[data-list-item]'))
  if (buttons.length === 0) return
  const index = buttons.indexOf(document.activeElement as HTMLElement)
  let next = index
  if (event.key === 'ArrowDown' || event.key === 'j') next = Math.min(buttons.length - 1, index + 1)
  if (event.key === 'ArrowUp' || event.key === 'k') next = Math.max(0, index - 1)
  if (event.key === 'Home') next = 0
  if (event.key === 'End') next = buttons.length - 1
  event.preventDefault()
  buttons[next]?.focus()
}

/**
 * Screen 11 (PRODUCT 10.4): the matching workbench. Bank lines on the left, the open items they settle on the right,
 * connector lines between them; a manual proposal from picked candidates; the checker's review queue with Claim next,
 * approve (a) and reject (r) by keyboard; auto-match progress over SSE (topic `matching`); ambiguous proposals listed
 * with their alternative solutions for a maker to resolve.
 */
export function WorkbenchPage() {
  const session = useSession()
  const userId = session.me.user.id
  const canPropose = session.can('matches:propose')
  const canApprove = session.can('matches:approve')
  const queryClient = useQueryClient()

  const [accountId, setAccountId] = useState('')
  const [filter, setFilter] = useState<LineFilter>('all')
  const [search, setSearch] = useState('')
  const [selectedLineId, setSelectedLineId] = useState<string | null>(null)
  const [focusGroupId, setFocusGroupId] = useState<string | null>(null)
  const [picked, setPicked] = useState<MatchCandidateDto[]>([])
  const [note, setNote] = useState('')
  const [rejecting, setRejecting] = useState(false)
  const [chosen, setChosen] = useState<string[]>([])
  const [traceId, setTraceId] = useState<string | null>(null)
  const [aiOnly, setAiOnly] = useState(false)
  const [progress, setProgress] = useState<AutoMatchProgress | null>(null)

  const accounts = useQuery(allMoneyAccountsQuery)
  const filters = useMemo(
    () => ({ moneyAccountId: accountId || undefined, state: LINE_FILTERS[filter].length > 0 ? LINE_FILTERS[filter] : undefined, leftover: filter === 'leftover' || undefined, q: search || undefined }),
    [accountId, filter, search],
  )
  const linesQ = useInfiniteQuery(bankLinesQuery(filters))
  const lines = flattenPages(linesQ.data)
  const openLinesQ = useInfiniteQuery(bankLinesQuery({ moneyAccountId: accountId || undefined, state: ['PROPOSED'] }))
  const queue = reviewQueueOf(flattenPages(openLinesQ.data))
  const ambiguousLines = flattenPages(openLinesQ.data).filter((line) => line.matchGroup?.ambiguous && line.matchGroup.state === 'PROPOSED')

  const selectedLine = lines.find((line) => line.id === selectedLineId) ?? flattenPages(openLinesQ.data).find((line) => line.id === selectedLineId)
  const groupId = focusGroupId ?? selectedLine?.matchGroup?.id ?? null
  const groupQ = useQuery({ ...matchGroupQuery(groupId ?? ''), enabled: groupId !== null })
  const group = groupId ? groupQ.data : undefined
  const resolvingAmbiguous = Boolean(group?.ambiguous && group.state === 'PROPOSED')
  const wantsCandidates = Boolean(selectedLine && (selectedLine.state === 'UNMATCHED' || (resolvingAmbiguous && selectedLine.matchGroup?.id === group?.id)))
  const candidatesQ = useQuery({ ...candidatesQuery(selectedLine?.id ?? ''), enabled: wantsCandidates })
  const candidates = wantsCandidates ? (candidatesQ.data?.candidates ?? []) : []
  const eventQ = useQuery({ ...matchEventQuery(group?.id ?? ''), enabled: group?.state === 'APPROVED' })

  const invalidate = () => queryClient.invalidateQueries({ queryKey: bankingKeys.all })

  const stream = useEventStream<MatchingEvents>(['matching'], {
    'auto-match.progress': (data) => {
      setProgress(data && typeof data === 'object' ? data : null)
      if (data?.done) void invalidate()
    },
    'match-queue.changed': () => void invalidate(),
    'bank-lines.changed': () => void invalidate(),
    'match-suggestions.changed': () => void invalidate(),
  })

  const selectLine = (line: BankLineDto) => {
    setSelectedLineId(line.id ?? null)
    setFocusGroupId(null)
    setPicked([])
    setNote('')
  }

  const rightRows = rightRowsOf(group, candidates)
  const connections = group ? connectionsOf(group) : []
  const plan = selectedLine ? planAllocations(selectedLine.amountMinor ?? 0, picked) : []
  const allocated = allocatedOf(plan)
  const difference = (selectedLine?.amountMinor ?? 0) - allocated
  const currency = selectedLine?.currency ?? group?.currency ?? 'EGP'

  // ---------------------------------------------------------------- commands

  const propose = useMutation({
    mutationFn: (alternative?: MatchAlternativeDto) => {
      const allocations = alternative
        ? (alternative.allocations ?? []).map((allocation) => ({
            accountKey: allocation.accountKey ?? '',
            openItemKey: allocation.openItemKey ?? '',
            amountMinor: allocation.amountMinor,
          }))
        : plan
      const bankLineIds = resolvingAmbiguous && group ? (group.bankLines ?? []).map((line) => line.bankLineId ?? '') : [selectedLine?.id ?? '']
      return bankingApi.propose({
        bankLineIds,
        allocations,
        note: note.trim() || undefined,
        resolvesMatchGroupId: resolvingAmbiguous ? group?.id : undefined,
      })
    },
    onSuccess: (created) => {
      queryClient.setQueryData(bankingKeys.group(created.id ?? ''), created)
      setFocusGroupId(created.id ?? null)
      setPicked([])
      setNote('')
      toast.success(t('banking.workbench.proposed'))
      void invalidate()
    },
    onError: (error) => toast.error(toProblemError(error).title),
  })

  // Only leftovers still listed count: a run or a colleague may have settled one that was chosen
  const chosenIds = chosen.filter((id) => lines.some((line) => line.id === id))
  const suggest = useMutation({
    mutationFn: () => bankingApi.suggestMatches(chosenIds),
    onSuccess: (run) => {
      setTraceId(run.correlationId)
      setChosen([])
    },
    onError: (error) => toast.error(toProblemError(error).title),
  })

  const claimNext = useMutation({
    mutationFn: () => bankingApi.claimNext(accountId || undefined, aiOnly ? 'AI' : undefined),
    onSuccess: (claimed) => {
      if (!claimed?.id) {
        toast.info(t('banking.queue.empty'))
        return
      }
      queryClient.setQueryData(bankingKeys.group(claimed.id), claimed)
      setFocusGroupId(claimed.id)
      setSelectedLineId(claimed.bankLines?.[0]?.bankLineId ?? null)
      setPicked([])
      void invalidate()
    },
    onError: (error) => toast.error(toProblemError(error).title),
  })

  const claim = useMutation({
    mutationFn: (target: MatchGroupDto) => bankingApi.claim(target.id ?? '', target.version ?? 0),
    onSuccess: (claimed) => {
      queryClient.setQueryData(bankingKeys.group(claimed.id ?? ''), claimed)
      setFocusGroupId(claimed.id ?? null)
    },
    onError: (error) => toast.error(toProblemError(error).title),
  })

  const release = useMutation({
    mutationFn: (target: MatchGroupDto) => bankingApi.release(target.id ?? '', target.version ?? 0),
    onSuccess: (released) => {
      queryClient.setQueryData(bankingKeys.group(released.id ?? ''), released)
      void invalidate()
    },
    onError: (error) => toast.error(toProblemError(error).title),
  })

  /** The checker's decision: claims the proposal first when the lease is not theirs yet. */
  const decide = async (target: MatchGroupDto, decision: 'APPROVE' | 'REJECT', reason?: string) => {
    let current = target
    if (!holdsLease(current, userId, Date.now())) current = await bankingApi.claim(current.id ?? '', current.version ?? 0)
    await bankingApi.decide(current.approvalRequestId ?? '', current.approvalVersion, decision, reason)
    const fresh = await queryClient.fetchQuery({ ...matchGroupQuery(current.id ?? ''), staleTime: 0 })
    queryClient.setQueryData(bankingKeys.group(fresh.id ?? ''), fresh)
    void invalidate()
    return fresh
  }

  const approve = useMutation({
    mutationFn: (target: MatchGroupDto) => decide(target, 'APPROVE'),
    onSuccess: () => toast.success(t('banking.review.approved')),
    onError: (error) => toast.error(toProblemError(error).title),
  })

  const block = approveBlock(group, userId, canApprove)
  const canDecide = block === null && !approve.isPending
  const busy = approve.isPending || claimNext.isPending || claim.isPending

  useHotkeys([
    { keys: 'a', enabled: Boolean(group && canDecide), handler: () => group && approve.mutate(group) },
    { keys: 'r', enabled: Boolean(group && block === null), handler: () => setRejecting(true) },
    { keys: 'n', enabled: canApprove && !busy, handler: () => claimNext.mutate() },
  ])

  const accountList = accounts.data ?? []
  const percent = progress?.total ? Math.min(100, Math.round(((progress.processed ?? 0) / progress.total) * 100)) : null

  return (
    <div>
      <PageHeader
        eyebrow={t('banking.workbench.eyebrow')}
        title={t('banking.workbench.title')}
        description={t('banking.workbench.summary')}
        meta={
          <span className="text-[13px] text-ink-3" data-testid="workbench-stream" data-status={stream.status}>
            {t(`banking.stream.${stream.status}`)}
          </span>
        }
        actions={
          canApprove ? (
            <Button type="button" data-testid="workbench-claim-next" disabled={busy} aria-busy={claimNext.isPending || undefined} onClick={() => claimNext.mutate()}>
              {claimNext.isPending ? <Spinner /> : <Inbox aria-hidden />}
              {t('banking.queue.claimNext')}
              <KbdHint keys="n" className="ms-1" />
            </Button>
          ) : null
        }
      />

      {progress ? (
        <div className="panel mb-3 flex items-center gap-3 px-3 py-2" role="status" data-testid="workbench-auto-match-progress">
          <span className="text-[13px] text-ink-2">
            {progress.done
              ? t('banking.autoMatch.done', { matched: progress.matched ?? 0, proposed: progress.proposed ?? 0 })
              : t('banking.autoMatch.running', { processed: progress.processed ?? 0, total: progress.total ?? 0 })}
          </span>
          {percent !== null ? <Progress value={percent} className="h-1.5 max-w-60" aria-label={t('banking.autoMatch.label')} /> : null}
        </div>
      ) : null}

      <div className="mb-3 flex flex-wrap items-end gap-3">
        <div className="grid gap-1">
          <Label htmlFor="workbench-account" className="text-xs text-ink-3">
            {t('banking.workbench.account')}
          </Label>
          <select
            id="workbench-account"
            className={SELECT_CLASS}
            value={accountId}
            data-testid="workbench-account"
            onChange={(event) => {
              setAccountId(event.target.value)
              setSelectedLineId(null)
              setFocusGroupId(null)
            }}
          >
            <option value="">{t('banking.workbench.allAccounts')}</option>
            {accountList.map((account) => (
              <option key={account.id} value={account.id}>
                {account.code} · {account.name}
              </option>
            ))}
          </select>
        </div>
        <ToggleGroup
          type="single"
          variant="outline"
          size="sm"
          spacing={0}
          value={filter}
          onValueChange={(value) => {
            if (value) setFilter(value as LineFilter)
          }}
          aria-label={t('banking.workbench.filter')}
          data-testid="workbench-filter"
        >
          {LINE_FILTER_KEYS.map((key) => (
            <ToggleGroupItem key={key} value={key} className="px-2.5 text-xs" data-testid={`workbench-filter-${testIdQualifier(key)}`}>
              {t(`banking.filter.${key}`)}
            </ToggleGroupItem>
          ))}
        </ToggleGroup>
        <div className="grid gap-1">
          <Label htmlFor="workbench-search" className="text-xs text-ink-3">
            {t('banking.workbench.search')}
          </Label>
          <input
            id="workbench-search"
            type="search"
            className={cn(SELECT_CLASS, 'w-60')}
            value={search}
            dir="auto"
            data-testid="workbench-search"
            onChange={(event) => setSearch(event.target.value)}
          />
        </div>
      </div>

      {canPropose && filter === 'leftover' ? <SuggestBar count={chosenIds.length} pending={suggest.isPending} onSuggest={() => suggest.mutate()} /> : null}

      {linesQ.error ? <ProblemAlert error={linesQ.error} onRetry={() => void linesQ.refetch()} className="mb-3" /> : null}

      <div className="grid gap-4 xl:grid-cols-[minmax(0,1fr)_20rem]">
        <div className="min-w-0">
          <ConnectorLines
            data-testid="workbench-connectors"
            connections={connections}
            leftLabel={t('banking.workbench.linesLabel')}
            rightLabel={t('banking.workbench.itemsLabel')}
            height="28rem"
            left={
              <LineList
                lines={lines}
                loading={linesQ.isPending}
                selectedId={selectedLineId}
                onSelect={selectLine}
                chosen={canPropose && filter === 'leftover' ? chosenIds : undefined}
                onChoose={(id) => setChosen(chosenIds.includes(id) ? chosenIds.filter((entry) => entry !== id) : [...chosenIds, id])}
                onTrace={setTraceId}
                hasMore={linesQ.hasNextPage}
                loadingMore={linesQ.isFetchingNextPage}
                onLoadMore={() => void linesQ.fetchNextPage()}
              />
            }
            right={
              <ItemList
                rows={rightRows}
                currency={currency}
                selectedLine={selectedLine}
                loading={(wantsCandidates && candidatesQ.isPending) || (groupId !== null && groupQ.isPending)}
                picked={picked}
                pickable={wantsCandidates && canPropose}
                onToggle={(candidate) =>
                  setPicked((current) =>
                    current.some((entry) => entry.openItemKey === candidate.openItemKey)
                      ? current.filter((entry) => entry.openItemKey !== candidate.openItemKey)
                      : [...current, candidate],
                  )
                }
              />
            }
          />
          {candidatesQ.error && wantsCandidates ? <ProblemAlert error={candidatesQ.error} className="mt-3" /> : null}

          {wantsCandidates && selectedLine && canPropose && !resolvingAmbiguous ? (
            <section className="panel mt-3 grid gap-3 p-3" aria-labelledby="workbench-proposal-title" data-testid="workbench-proposal">
              <h2 id="workbench-proposal-title" className="text-sm font-semibold">
                {t('banking.proposal.title')}
              </h2>
              <KeyValue
                columns={3}
                items={[
                  { label: t('banking.proposal.bankAmount'), value: <Money minor={selectedLine.amountMinor ?? 0} currency={currency} /> },
                  { label: t('banking.proposal.allocated'), value: <Money minor={allocated} currency={currency} data-testid="workbench-allocated" /> },
                  {
                    label: t('banking.proposal.difference'),
                    value: <Money minor={difference} currency={currency} data-testid="workbench-difference" />,
                  },
                ]}
              />
              <div className="grid gap-1.5">
                <Label htmlFor="workbench-note">{t('banking.proposal.note')}</Label>
                <Textarea id="workbench-note" rows={2} value={note} dir="auto" onChange={(event) => setNote(event.target.value)} />
              </div>
              <div className="flex items-center gap-2">
                <Button
                  type="button"
                  data-testid="workbench-propose"
                  disabled={picked.length === 0 || propose.isPending}
                  aria-busy={propose.isPending || undefined}
                  onClick={() => propose.mutate(undefined)}
                >
                  {propose.isPending ? <Spinner /> : <Hand aria-hidden />}
                  {t('banking.proposal.propose')}
                </Button>
                <span className="text-[13px] text-ink-3">{t('banking.proposal.hint', { count: picked.length })}</span>
              </div>
            </section>
          ) : null}

          {group ? (
            <GroupPanel
              group={group}
              userId={userId}
              block={block}
              canDecide={canDecide}
              canPropose={canPropose}
              approving={approve.isPending}
              resolving={propose.isPending}
              journalId={eventQ.data?.journalId ?? undefined}
              onApprove={() => approve.mutate(group)}
              onReject={() => setRejecting(true)}
              onClaim={() => claim.mutate(group)}
              onRelease={() => release.mutate(group)}
              onResolve={(alternative) => propose.mutate(alternative)}
            />
          ) : groupId && groupQ.error ? (
            <ProblemAlert error={groupQ.error} className="mt-3" onRetry={() => void groupQ.refetch()} />
          ) : null}
        </div>

        <aside className="grid content-start gap-4">
          <ReviewQueue
            lines={queue}
            canApprove={canApprove}
            activeGroupId={groupId}
            aiOnly={aiOnly}
            onAiOnly={setAiOnly}
            onOpen={(line) => {
              setSelectedLineId(line.id ?? null)
              setFocusGroupId(line.matchGroup?.id ?? null)
            }}
          />
          <AmbiguousList
            lines={ambiguousLines}
            onOpen={(line) => {
              setSelectedLineId(line.id ?? null)
              setFocusGroupId(line.matchGroup?.id ?? null)
            }}
          />
          <p className="text-xs text-ink-3">
            {t('banking.keys.hint')} <KbdHint keys="a" /> {t('banking.keys.approve')} · <KbdHint keys="r" /> {t('banking.keys.reject')} ·{' '}
            <KbdHint keys="n" /> {t('banking.keys.claimNext')}
          </p>
        </aside>
      </div>

      <AiTraceDrawer correlationId={traceId} onClose={() => setTraceId(null)} reasonLabel={aiReasonLabel} />

      {rejecting && group ? (
        <RejectDialog
          onClose={() => setRejecting(false)}
          onConfirm={async (reason) => {
            await decide(group, 'REJECT', reason)
            toast.success(t('banking.review.rejected'))
            setRejecting(false)
          }}
        />
      ) : null}
    </div>
  )
}

// ------------------------------------------------------------------------------------------------- left list

function LineList({
  lines,
  loading,
  selectedId,
  onSelect,
  chosen,
  onChoose,
  onTrace,
  hasMore,
  loadingMore,
  onLoadMore,
}: {
  lines: BankLineDto[]
  loading: boolean
  selectedId: string | null
  onSelect: (line: BankLineDto) => void
  /** The lines chosen for AI suggestions; undefined outside the Leftovers filter. */
  chosen?: string[]
  onChoose: (lineId: string) => void
  onTrace: (correlationId: string) => void
  hasMore: boolean
  loadingMore: boolean
  onLoadMore: () => void
}) {
  if (loading) {
    return (
      <p className="flex items-center gap-2 p-4 text-[13px] text-ink-3">
        <Spinner /> {t('banking.workbench.loadingLines')}
      </p>
    )
  }
  if (lines.length === 0) {
    return <EmptyState variant="bare" icon={CircleSlash} title={t('banking.workbench.noLines')} description={t('banking.workbench.noLinesHint')} />
  }
  return (
    <div>
      <ul className="divide-y divide-line" aria-label={t('banking.workbench.linesLabel')} onKeyDown={listKeys} data-testid="workbench-lines">
        {lines.map((line) => {
          const selected = line.id === selectedId
          const group = line.matchGroup
          return (
            <li key={line.id} data-connector-key={lineKey(line.id ?? '')}>
              {chosen ? (
                <AiControl feature="matchSuggest" className="float-start px-3 pt-3">
                  <Checkbox
                    checked={chosen.includes(line.id ?? '')}
                    disabled={!chosen.includes(line.id ?? '') && chosen.length >= SUGGEST_BATCH_MAX}
                    aria-label={`${t('banking.ai.select')}: ${line.narration ?? ''}`}
                    data-testid={`banking-ai-select-${line.id}`}
                    onCheckedChange={() => onChoose(line.id ?? '')}
                  />
                </AiControl>
              ) : null}
              <button
                type="button"
                data-list-item
                aria-current={selected || undefined}
                data-testid={`workbench-line-${line.id}`}
                onClick={() => onSelect(line)}
                className={cn(
                  'grid w-full grid-cols-[auto_minmax(0,1fr)_auto] items-center gap-x-3 gap-y-0.5 px-3 py-2 text-start text-[13px] outline-none',
                  'hover:bg-hover focus-visible:bg-hover focus-visible:ring-2 focus-visible:ring-ring/40 focus-visible:ring-inset',
                  selected && 'bg-money-subtle',
                )}
              >
                <span className="text-ink-3">
                  <BusinessDate value={line.valueDate ?? line.bookingDate ?? ''} format="short" />
                </span>
                <BidiText className="truncate text-ink">{line.narration ?? ''}</BidiText>
                <Money minor={line.amountMinor ?? 0} currency={line.currency ?? 'EGP'} className="justify-self-end" />
                <span className="col-start-2 flex flex-wrap items-center gap-1.5">
                  <StatusChip {...statusChipProps(LINE_STATUS, line.state ?? '')} data-testid={`workbench-line-state-${line.id}`} />
                  {line.reference ? <CodeId className="text-xs" value={line.reference ?? ""} /> : null}
                  {group?.strategy ? <span className="text-xs text-ink-3">{strategyLabel(group.strategy)}</span> : null}
                  {line.category ? <span className="text-xs text-ink-3">{categoryLabel(line.category)}</span> : null}
                  {group?.ambiguous && group.state === 'PROPOSED' ? (
                    <StatusChip tone="caution" icon={Split} label={t('banking.workbench.ambiguous')} data-testid={`workbench-ambiguous-${group.id}`} />
                  ) : null}
                </span>
              </button>
              <SuggestionRow line={line} onTrace={onTrace} />
            </li>
          )
        })}
      </ul>
      {hasMore ? (
        <div className="p-2">
          <Button type="button" variant="outline" size="sm" disabled={loadingMore} onClick={onLoadMore} data-testid="workbench-lines-more">
            {loadingMore ? <Spinner /> : null}
            {t('banking.workbench.loadMore')}
          </Button>
        </div>
      ) : null}
    </div>
  )
}

// ------------------------------------------------------------------------------------------------ right list

function ItemList({
  rows,
  currency,
  selectedLine,
  loading,
  picked,
  pickable,
  onToggle,
}: {
  rows: ReturnType<typeof rightRowsOf>
  currency: string
  selectedLine: BankLineDto | undefined
  loading: boolean
  picked: MatchCandidateDto[]
  pickable: boolean
  onToggle: (candidate: MatchCandidateDto) => void
}) {
  if (!selectedLine) {
    return <EmptyState variant="bare" icon={Inbox} title={t('banking.workbench.pickLine')} description={t('banking.workbench.pickLineHint')} />
  }
  if (loading) {
    return (
      <p className="flex items-center gap-2 p-4 text-[13px] text-ink-3">
        <Spinner /> {t('banking.workbench.loadingItems')}
      </p>
    )
  }
  if (rows.length === 0) {
    return <EmptyState variant="bare" icon={CircleSlash} title={t('banking.workbench.noItems')} description={t('banking.workbench.noItemsHint')} />
  }
  return (
    <ul className="divide-y divide-line" aria-label={t('banking.workbench.itemsLabel')} onKeyDown={listKeys} data-testid="workbench-items">
      {rows.map((row) => {
        if (row.kind === 'allocation') {
          return (
            <li
              key={row.key}
              data-connector-key={itemKey(row.key)}
              className="grid grid-cols-[minmax(0,1fr)_auto] gap-x-3 px-3 py-2 text-[13px]"
              data-testid={`workbench-allocation-${testIdQualifier(row.key)}`}
            >
              <CodeId className="truncate text-xs" value={row.key ?? ""} />
              <Money minor={row.allocation.amountMinor ?? 0} currency={currency} className="justify-self-end" />
              <span className="text-xs text-ink-3">{t('banking.workbench.allocatedHere')}</span>
            </li>
          )
        }
        const candidate = row.candidate
        const isPicked = picked.some((entry) => entry.openItemKey === candidate.openItemKey)
        const position = picked.findIndex((entry) => entry.openItemKey === candidate.openItemKey)
        return (
          <li key={row.key} data-connector-key={itemKey(row.key)}>
            <button
              type="button"
              data-list-item
              role="checkbox"
              aria-checked={isPicked}
              disabled={!pickable}
              data-testid={`workbench-candidate-${testIdQualifier(row.key)}`}
              onClick={() => onToggle(candidate)}
              className={cn(
                'grid w-full grid-cols-[auto_minmax(0,1fr)_auto] items-center gap-x-3 gap-y-0.5 px-3 py-2 text-start text-[13px] outline-none',
                'hover:bg-hover focus-visible:bg-hover focus-visible:ring-2 focus-visible:ring-ring/40 focus-visible:ring-inset disabled:cursor-default',
                isPicked && 'bg-money-subtle',
              )}
            >
              <span
                aria-hidden
                className={cn(
                  'grid size-4 place-items-center rounded-sm border text-[10px] font-semibold',
                  isPicked ? 'border-money bg-money text-white' : 'border-input',
                )}
              >
                {isPicked ? position + 1 : ''}
              </span>
              <CodeId className="truncate text-xs" value={candidate.openItemKey ?? ""} />
              <Money minor={candidate.availableMinor ?? candidate.balanceMinor ?? 0} currency={currency} className="justify-self-end" />
              <span className="col-start-2 flex flex-wrap gap-x-2 text-xs text-ink-3">
                {candidate.partyCode ? <span>{candidate.partyCode}</span> : null}
                {candidate.openedOn ? <BusinessDate value={candidate.openedOn} format="short" /> : null}
                {candidate.amountDeltaMinor === 0 ? <span>{t('banking.candidate.exactAmount')}</span> : null}
                {candidate.dateDistanceBd !== undefined ? <span>{t('banking.candidate.days', { count: candidate.dateDistanceBd })}</span> : null}
                {candidate.score !== undefined ? <span>{t('banking.candidate.score', { score: formatNumber(Math.round(candidate.score * 100)) })}</span> : null}
              </span>
            </button>
          </li>
        )
      })}
    </ul>
  )
}

// ----------------------------------------------------------------------------------------------- group panel

function GroupPanel({
  group,
  userId,
  block,
  canDecide,
  canPropose,
  approving,
  resolving,
  journalId,
  onApprove,
  onReject,
  onClaim,
  onRelease,
  onResolve,
}: {
  group: MatchGroupDto
  userId: string
  block: ReturnType<typeof approveBlock>
  canDecide: boolean
  canPropose: boolean
  approving: boolean
  resolving: boolean
  journalId: string | undefined
  onApprove: () => void
  onReject: () => void
  onClaim: () => void
  onRelease: () => void
  onResolve: (alternative: MatchAlternativeDto) => void
}) {
  const currency = group.currency ?? 'EGP'
  const now = useNow()
  const leased = holdsLease(group, userId, now)
  const leasedByOther = Boolean(group.claimedBy && group.claimedBy !== userId && group.claimExpiresAt && Date.parse(group.claimExpiresAt) > now)
  const reasonId = `workbench-approve-reason-${group.id}`
  const blockText = block ? t(`banking.review.block.${block}`) : null
  const items: KeyValueItem[] = [
    { label: t('banking.group.strategy'), value: strategyLabel(group.strategy) },
    { label: t('banking.group.actor'), value: actorLabel(group.actorKind) },
    { label: t('banking.group.amount'), value: <Money minor={group.amountMinor ?? 0} currency={currency} /> },
    { label: t('banking.group.allocated'), value: <Money minor={group.allocatedMinor ?? 0} currency={currency} /> },
    { label: t('banking.group.difference'), value: <Money minor={group.differenceMinor ?? 0} currency={currency} data-testid="workbench-group-difference" /> },
  ]
  if (group.differenceAccountKey) items.push({ label: t('banking.group.differenceAccount'), value: <CodeId value={group.differenceAccountKey ?? ""} /> })
  if (group.valueDate) items.push({ label: t('banking.group.valueDate'), value: <BusinessDate value={group.valueDate} /> })

  const approveButton = (
    <Button
      type="button"
      data-testid="workbench-approve"
      disabled={!canDecide}
      aria-describedby={blockText ? reasonId : undefined}
      aria-busy={approving || undefined}
      onClick={onApprove}
    >
      {approving ? <Spinner /> : <ThumbsUp aria-hidden />}
      {t('banking.review.approve')}
      <KbdHint keys="a" className="ms-1" />
    </Button>
  )

  return (
    <section className="panel mt-3 grid gap-3 p-3" aria-labelledby="workbench-group-title" data-testid="workbench-group" data-group-id={group.id}>
      <div className="flex flex-wrap items-center gap-2">
        <h2 id="workbench-group-title" className="text-sm font-semibold">
          {t('banking.group.title')}
        </h2>
        <StatusChip {...statusChipProps(GROUP_STATUS, group.state ?? '')} data-testid="workbench-group-state" />
        {group.ambiguous ? <StatusChip tone="caution" icon={TriangleAlert} label={t('banking.workbench.ambiguous')} /> : null}
        {group.actorKind === 'AI' ? <AiProposalChip approvalRequestId={group.approvalRequestId} /> : null}
        {leased ? <span className="text-xs text-ink-3">{t('banking.review.leasedToYou')}</span> : null}
        {leasedByOther ? <span className="text-xs text-ink-3">{t('banking.review.leasedToOther')}</span> : null}
      </div>
      <KeyValue columns={3} items={items} />
      {group.note ? <BidiText className="text-[13px] text-ink-2">{group.note}</BidiText> : null}

      {group.state === 'PROPOSED' && !group.ambiguous ? (
        <div className="flex flex-wrap items-center gap-2">
          {blockText ? (
            <Tooltip>
              <TooltipTrigger asChild>
                <span tabIndex={0} className="rounded-lg outline-none focus-visible:ring-2 focus-visible:ring-ring/40">
                  {approveButton}
                </span>
              </TooltipTrigger>
              <TooltipContent>{blockText}</TooltipContent>
            </Tooltip>
          ) : (
            approveButton
          )}
          <Button type="button" variant="outline" data-testid="workbench-reject" disabled={block !== null} onClick={onReject}>
            <ThumbsDown aria-hidden />
            {t('banking.review.reject')}
            <KbdHint keys="r" className="ms-1" />
          </Button>
          {block === null && !leased ? (
            <Button type="button" variant="outline" data-testid="workbench-claim" onClick={onClaim}>
              <Hand aria-hidden />
              {t('banking.review.claimThis')}
            </Button>
          ) : null}
          {leased ? (
            <Button type="button" variant="ghost" data-testid="workbench-release" onClick={onRelease}>
              <Unlock aria-hidden />
              {t('banking.review.release')}
            </Button>
          ) : null}
          {blockText ? (
            <p id={reasonId} className="basis-full text-[13px] text-ink-3" data-testid="workbench-approve-reason">
              {blockText}
            </p>
          ) : null}
        </div>
      ) : null}

      {group.ambiguous && group.state === 'PROPOSED' ? (
        <div className="grid gap-2" data-testid="workbench-alternatives">
          <p className="text-[13px] text-ink-2">{t('banking.ambiguous.explain', { count: (group.alternatives ?? []).length + 1 })}</p>
          <ol className="grid gap-2">
            {[{ allocations: group.allocations, differenceMinor: group.differenceMinor }, ...(group.alternatives ?? [])].map((alternative, index) => (
              <li key={index} className="rounded-md border border-line p-2" data-testid={`workbench-alternative-${index}`}>
                <div className="mb-1 flex items-center justify-between gap-2">
                  <span className="text-xs font-medium text-ink-2">{t('banking.ambiguous.solution', { n: index + 1 })}</span>
                  {canPropose ? (
                    <Button type="button" size="sm" variant="outline" disabled={resolving} onClick={() => onResolve(alternative)} data-testid={`workbench-resolve-${index}`}>
                      {t('banking.ambiguous.choose')}
                    </Button>
                  ) : null}
                </div>
                <ul className="grid gap-0.5 text-[13px]">
                  {(alternative.allocations ?? []).map((allocation) => (
                    <li key={allocation.openItemKey} className="flex justify-between gap-3">
                      <CodeId className="text-xs" value={allocation.openItemKey ?? ""} />
                      <Money minor={allocation.amountMinor ?? 0} currency={currency} />
                    </li>
                  ))}
                </ul>
              </li>
            ))}
          </ol>
        </div>
      ) : null}

      {group.state === 'APPROVED' ? (
        journalId ? (
          <p className="flex items-center gap-2 text-[13px]">
            <FileText aria-hidden className="size-4 text-ink-3" />
            <Link to={journalPath(journalId)} className="text-money underline-offset-2 hover:underline" data-testid="workbench-clearing-journal">
              {t('banking.group.clearingJournal')}
            </Link>
          </p>
        ) : (
          <p className="flex items-center gap-2 text-[13px] text-ink-3" role="status" data-testid="workbench-journal-pending">
            <Spinner /> {t('banking.group.journalPending')}
          </p>
        )
      ) : null}
      {group.state === 'REJECTED' && group.rejectionReason ? (
        <p className="text-[13px] text-ink-2">
          {t('banking.group.rejectedBecause')} <BidiText>{group.rejectionReason}</BidiText>
        </p>
      ) : null}
    </section>
  )
}

// ----------------------------------------------------------------------------------------------- side lists

function ReviewQueue({
  lines,
  canApprove,
  activeGroupId,
  aiOnly,
  onAiOnly,
  onOpen,
}: {
  lines: BankLineDto[]
  canApprove: boolean
  activeGroupId: string | null
  aiOnly: boolean
  onAiOnly: (value: boolean) => void
  onOpen: (line: BankLineDto) => void
}) {
  return (
    <section className="panel p-3" aria-labelledby="workbench-queue-title" data-testid="workbench-queue">
      <h2 id="workbench-queue-title" className="mb-2 text-sm font-semibold">
        {t('banking.queue.title', { count: lines.length })}
      </h2>
      {lines.length === 0 ? (
        <p className="text-[13px] text-ink-3">{t('banking.queue.none')}</p>
      ) : (
        <ul className="grid gap-1" onKeyDown={listKeys}>
          {lines.map((line) => (
            <li key={line.matchGroup?.id}>
              <button
                type="button"
                data-list-item
                aria-current={line.matchGroup?.id === activeGroupId || undefined}
                data-testid={`workbench-queue-${line.matchGroup?.id}`}
                onClick={() => onOpen(line)}
                className="grid w-full grid-cols-[minmax(0,1fr)_auto] gap-x-2 rounded-md px-2 py-1.5 text-start text-[13px] outline-none hover:bg-hover focus-visible:ring-2 focus-visible:ring-ring/40 aria-[current]:bg-money-subtle"
              >
                <BidiText className="truncate">{line.narration ?? ''}</BidiText>
                <Money minor={line.amountMinor ?? 0} currency={line.currency ?? 'EGP'} />
                <span className="text-xs text-ink-3">
                  {strategyLabel(line.matchGroup?.strategy)} · {actorLabel(line.matchGroup?.actorKind)}
                  {line.matchGroup?.claimedBy ? ` · ${t('banking.queue.claimed')}` : ''}
                </span>
              </button>
            </li>
          ))}
        </ul>
      )}
      {canApprove && (aiOnly || lines.some((line) => line.matchGroup?.actorKind === 'AI')) ? (
        <div className="mt-2 flex items-center gap-2">
          <Checkbox id="workbench-queue-ai-only" data-testid="workbench-queue-ai-only" checked={aiOnly} onCheckedChange={(value) => onAiOnly(value === true)} />
          <Label htmlFor="workbench-queue-ai-only" className="text-xs">
            {t('banking.queue.aiOnly')}
          </Label>
        </div>
      ) : null}
      {!canApprove ? <p className="mt-2 text-xs text-ink-3">{t('banking.queue.checkerOnly')}</p> : null}
    </section>
  )
}

function AmbiguousList({ lines, onOpen }: { lines: BankLineDto[]; onOpen: (line: BankLineDto) => void }) {
  if (lines.length === 0) return null
  return (
    <section className="panel p-3" aria-labelledby="workbench-ambiguous-title" data-testid="workbench-ambiguous-list">
      <h2 id="workbench-ambiguous-title" className="mb-1 text-sm font-semibold">
        {t('banking.ambiguous.title', { count: lines.length })}
      </h2>
      <p className="mb-2 text-xs text-ink-3">{t('banking.ambiguous.hint')}</p>
      <ul className="grid gap-1" onKeyDown={listKeys}>
        {lines.map((line) => (
          <li key={line.id}>
            <button
              type="button"
              data-list-item
              onClick={() => onOpen(line)}
              className="grid w-full grid-cols-[minmax(0,1fr)_auto] gap-x-2 rounded-md px-2 py-1.5 text-start text-[13px] outline-none hover:bg-hover focus-visible:ring-2 focus-visible:ring-ring/40"
            >
              <BidiText className="truncate">{line.narration ?? ''}</BidiText>
              <Money minor={line.amountMinor ?? 0} currency={line.currency ?? 'EGP'} />
            </button>
          </li>
        ))}
      </ul>
    </section>
  )
}

function RejectDialog({ onClose, onConfirm }: { onClose: () => void; onConfirm: (reason: string) => Promise<void> }) {
  const [reason, setReason] = useState('')
  const [missing, setMissing] = useState(false)
  return (
    <ConfirmDialog
      open
      onOpenChange={(next) => {
        if (!next) onClose()
      }}
      title={t('banking.review.rejectTitle')}
      description={t('banking.review.rejectDetail')}
      confirmLabel={t('banking.review.rejectConfirm')}
      confirmTestId="workbench-reject-confirm"
      tone="danger"
      icon={ThumbsDown}
      onConfirm={() => {
        if (!reason.trim()) {
          setMissing(true)
          return Promise.reject(new Error(t('banking.review.reasonRequired')))
        }
        return onConfirm(reason.trim())
      }}
    >
      <div className="grid gap-1.5">
        <Label htmlFor="workbench-reject-reason">{t('banking.review.reason')}</Label>
        <Textarea
          id="workbench-reject-reason"
          data-testid="workbench-reject-reason"
          rows={3}
          dir="auto"
          value={reason}
          aria-invalid={missing || undefined}
          onChange={(event) => {
            setReason(event.target.value)
            setMissing(false)
          }}
        />
      </div>
    </ConfirmDialog>
  )
}
