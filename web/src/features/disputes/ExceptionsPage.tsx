import { useInfiniteQuery, useMutation, useQueryClient } from '@tanstack/react-query'
import { ArrowRight, Hourglass, Scale, ShieldAlert, TriangleAlert } from 'lucide-react'
import { useMemo, useState } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router'
import { toast } from 'sonner'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { CodeId } from '@/components/kit/CodeId'
import { ConfirmDialog } from '@/components/kit/ConfirmDialog'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { Drawer } from '@/components/kit/Drawer'
import { KeyValue, type KeyValueItem } from '@/components/kit/KeyValue'
import { Money, MoneyCell } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { Button } from '@/components/ui/button'
import { Label } from '@/components/ui/label'
import { Textarea } from '@/components/ui/textarea'
import { ToggleGroup, ToggleGroupItem } from '@/components/ui/toggle-group'
import { useSession } from '@/features/auth/session'
import { formatDueIn, formatMoney, t } from '@/i18n'
import { ProblemError, toProblemError } from '@/lib/api'
import { flattenPages } from '@/lib/query'
import { cn } from '@/lib/utils'
import { claimPath, disputesApi, disputesKeys, type ExceptionDto, type ExceptionFilters, exceptionsQuery } from './api'
import {
  EXCEPTION_STATUS,
  exceptionTypeLabel,
  EXPIRING_WITHIN_BUSINESS_DAYS,
  liabilityRuleLabel,
  STATE_VIEW_KEYS,
  STATE_VIEWS,
  type StateView,
  TYPE_GROUP_KEYS,
  TYPE_GROUPS,
  type TypeGroup,
  WRITE_OFF_FROM,
} from './statuses'

const DEFAULT_CURRENCY = 'EGP'

function filtersOf(view: StateView, group: TypeGroup): ExceptionFilters {
  const states = STATE_VIEWS[view]
  const types = TYPE_GROUPS[group]
  return {
    state: states.length > 0 ? states : undefined,
    type: types.length > 0 ? types : undefined,
    expiringWithinBusinessDays: view === 'expiring' ? EXPIRING_WITHIN_BUSINESS_DAYS : undefined,
  }
}

function isStateView(value: string | null): value is StateView {
  return value !== null && (STATE_VIEW_KEYS as string[]).includes(value)
}

function isTypeGroup(value: string | null): value is TypeGroup {
  return value !== null && (TYPE_GROUP_KEYS as string[]).includes(value)
}

/** Deadline wording only while the claim window still matters (the exception is open or in an unsent claim). */
function deadlineMatters(row: ExceptionDto): boolean {
  return row.state === 'OPEN' || row.state === 'IN_CLAIM'
}

/** The claim-window countdown: the date, then "Due in 3 business days" (ochre within the expiring horizon). */
function Deadline({ row }: { row: ExceptionDto }) {
  const days = row.businessDaysToDeadline
  const urgent = deadlineMatters(row) && days !== undefined && days <= EXPIRING_WITHIN_BUSINESS_DAYS
  return (
    <span className="flex min-w-0 items-baseline gap-2">
      <BusinessDate value={row.deadlineDate} format="short" />
      {deadlineMatters(row) && days !== undefined ? (
        <span className={cn('truncate text-xs', urgent ? (days < 0 ? 'text-negative' : 'text-caution') : 'text-ink-3')}>
          {urgent ? <Hourglass aria-hidden className="me-0.5 inline size-3 align-[-1px]" /> : null}
          {formatDueIn(days)}
        </span>
      ) : null}
    </span>
  )
}

/** Exposure, claimable, recovered: the claimable amount marks a contract cap. */
function Claimable({ row }: { row: ExceptionDto }) {
  const currency = row.currency ?? DEFAULT_CURRENCY
  return (
    <span className="flex items-center justify-end gap-1">
      {row.capped ? (
        <span title={t('disputes.exceptions.cappedAt', { cap: formatCap(row.liabilityCapMinor, currency) })} className="inline-flex text-caution">
          <Scale aria-hidden className="size-3.5" />
          <span className="sr-only">{t('disputes.exceptions.cappedAt', { cap: formatCap(row.liabilityCapMinor, currency) })}</span>
        </span>
      ) : null}
      <Money minor={row.claimableMinor ?? 0} currency={currency} />
    </span>
  )
}

function formatCap(capMinor: number | undefined, currency: string): string {
  return capMinor === undefined ? t('disputes.exceptions.capUnknown') : formatMoney(capMinor, currency)
}

function selectionLabel(row: ExceptionDto): string {
  return t('disputes.exceptions.selectRow', { reference: row.awb ?? row.evidenceKey ?? exceptionTypeLabel(row.type) })
}

/**
 * Screen 14 (PRODUCT 10.4): exceptions by state view and type family, nearest deadline first. The expiring queue sits
 * on top; open exceptions of one provider are picked into a claim; dismissing and requesting a write-off take a reason.
 */
export function ExceptionsPage() {
  const session = useSession()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const [params, setParams] = useSearchParams()
  const viewParam = params.get('view')
  const groupParam = params.get('type')
  const view: StateView = isStateView(viewParam) ? viewParam : 'open'
  const group: TypeGroup = isTypeGroup(groupParam) ? groupParam : 'all'
  const filters = useMemo(() => filtersOf(view, group), [view, group])

  const canClaim = session.can('claims:manage')
  const list = useInfiniteQuery(exceptionsQuery(filters))
  const rows = useMemo(() => flattenPages(list.data), [list.data])
  const expiring = useInfiniteQuery(exceptionsQuery({ expiringWithinBusinessDays: EXPIRING_WITHIN_BUSINESS_DAYS }))
  const expiringCount = flattenPages(expiring.data).length

  // Picked rows survive a change of view: the map keeps the row as it was when picked.
  const [picked, setPicked] = useState<ReadonlyMap<string, ExceptionDto>>(new Map())
  const [detail, setDetail] = useState<ExceptionDto | null>(null)

  const setFilter = (key: 'view' | 'type', value: string, fallback: string) => {
    setParams(
      (current) => {
        const next = new URLSearchParams(current)
        if (value === fallback) next.delete(key)
        else next.set(key, value)
        return next
      },
      { replace: true },
    )
  }

  const toggle = (row: ExceptionDto) => {
    if (!row.id) return
    setPicked((current) => {
      const next = new Map(current)
      if (next.has(row.id ?? '')) next.delete(row.id ?? '')
      else next.set(row.id ?? '', row)
      return next
    })
  }

  const pickedRows = [...picked.values()]
  const providers = new Set(pickedRows.map((row) => row.providerPartyId))
  const mixedProviders = providers.size > 1

  const createClaim = useMutation({
    mutationFn: () => disputesApi.createClaim({ exceptionIds: pickedRows.map((row) => row.id ?? '') }),
    meta: { silentError: true },
    onSuccess: async (claim) => {
      setPicked(new Map())
      toast.success(t('disputes.exceptions.claimCreated', { number: claim.number ?? '' }))
      await queryClient.invalidateQueries({ queryKey: disputesKeys.all })
      if (claim.id) void navigate(claimPath(claim.id))
    },
  })

  const columns = useMemo<DataTableColumn<ExceptionDto>[]>(() => {
    const base: DataTableColumn<ExceptionDto>[] = [
      {
        id: 'type',
        header: t('disputes.exceptions.col.type'),
        minWidth: 200,
        cell: (row) => (
          <span className="flex min-w-0 flex-col leading-tight" title={row.summaryEn}>
            <span className="truncate" data-testid={`disputes-exception-type-${row.type}`}>
              {exceptionTypeLabel(row.type)}
            </span>
          </span>
        ),
      },
      { id: 'provider', header: t('disputes.exceptions.col.provider'), width: 100, cell: (row) => (row.providerCode ? <CodeId value={row.providerCode} /> : null) },
      {
        id: 'reference',
        header: t('disputes.exceptions.col.reference'),
        width: 150,
        cell: (row) =>
          row.awb ? <CodeId value={row.awb} /> : <span className="text-ink-3">{t('disputes.exceptions.statementLevel')}</span>,
      },
      {
        id: 'exposure',
        header: t('disputes.exceptions.col.exposure'),
        numeric: true,
        width: 140,
        cell: (row) => <MoneyCell minor={row.exposureMinor ?? 0} currency={row.currency ?? DEFAULT_CURRENCY} />,
      },
      { id: 'claimable', header: t('disputes.exceptions.col.claimable'), numeric: true, width: 150, cell: (row) => <Claimable row={row} /> },
      { id: 'deadline', header: t('disputes.exceptions.col.deadline'), width: 230, cell: (row) => <Deadline row={row} /> },
      {
        id: 'state',
        header: t('disputes.exceptions.col.state'),
        width: 170,
        cell: (row) => <StatusChip {...statusChipProps(EXCEPTION_STATUS, row.state)} data-testid={`exceptions-state-${row.id}`} />,
      },
      {
        id: 'claim',
        header: t('disputes.exceptions.col.claim'),
        width: 130,
        cell: (row) =>
          row.claimId ? (
            <Link to={claimPath(row.claimId)} className="code-id underline-offset-2 hover:underline">
              {row.claimNumber ?? t('disputes.exceptions.openClaim')}
            </Link>
          ) : null,
      },
    ]
    if (!canClaim) return base
    const select: DataTableColumn<ExceptionDto> = {
      id: 'select',
      header: t('disputes.exceptions.col.select'),
      width: 64,
      align: 'center',
      cell: (row) => (
        <input
          type="checkbox"
          className="size-4 cursor-pointer accent-[var(--money)] align-middle disabled:cursor-not-allowed"
          data-testid={`exceptions-select-${row.id}`}
          aria-label={selectionLabel(row)}
          checked={picked.has(row.id ?? '')}
          disabled={row.state !== 'OPEN' && !picked.has(row.id ?? '')}
          onChange={() => toggle(row)}
        />
      ),
    }
    return [select, ...base]
  }, [canClaim, picked])

  return (
    <div>
      <PageHeader
        title={t('disputes.exceptions.title')}
        description={t('disputes.exceptions.summary')}
        actions={
          canClaim ? (
            <Button
              type="button"
              data-testid="exceptions-create-claim"
              disabled={picked.size === 0 || mixedProviders || createClaim.isPending}
              aria-busy={createClaim.isPending || undefined}
              onClick={() => createClaim.mutate()}
            >
              {t('disputes.exceptions.createClaim', { count: picked.size })}
              <ArrowRight aria-hidden className="rtl:rotate-180" />
            </Button>
          ) : null
        }
      />

      {expiringCount > 0 && view !== 'expiring' ? (
        <div
          className="mb-4 flex flex-wrap items-center justify-between gap-3 rounded-lg border border-caution-line bg-caution-subtle px-3.5 py-2.5 text-[13px]"
          data-testid="exceptions-expiring-banner"
        >
          <p className="flex items-center gap-2 text-ink">
            <TriangleAlert aria-hidden className="size-4 text-caution" />
            {t('disputes.exceptions.expiringBanner', {
              count: expiringCount,
              more: expiring.hasNextPage ? 'yes' : 'no',
              days: EXPIRING_WITHIN_BUSINESS_DAYS,
            })}
          </p>
          <Button type="button" variant="outline" size="sm" onClick={() => setFilter('view', 'expiring', 'open')}>
            {t('disputes.exceptions.showExpiring')}
          </Button>
        </div>
      ) : null}

      <div className="mb-3 flex flex-wrap items-center gap-x-4 gap-y-2">
        <ToggleGroup
          type="single"
          variant="outline"
          size="sm"
          spacing={0}
          value={view}
          onValueChange={(value) => {
            if (value) setFilter('view', value, 'open')
          }}
          aria-label={t('disputes.exceptions.filter.state')}
          data-testid="exceptions-state-view"
        >
          {STATE_VIEW_KEYS.map((key) => (
            <ToggleGroupItem key={key} value={key} className="px-2.5 text-xs" data-testid={`exceptions-view-${key}`}>
              {t(`disputes.exceptions.view.${key}`, { days: EXPIRING_WITHIN_BUSINESS_DAYS })}
            </ToggleGroupItem>
          ))}
        </ToggleGroup>
        <ToggleGroup
          type="single"
          variant="outline"
          size="sm"
          spacing={0}
          value={group}
          onValueChange={(value) => {
            if (value) setFilter('type', value, 'all')
          }}
          aria-label={t('disputes.exceptions.filter.type')}
          data-testid="exceptions-type-view"
        >
          {TYPE_GROUP_KEYS.map((key) => (
            <ToggleGroupItem key={key} value={key} className="px-2.5 text-xs" data-testid={`exceptions-type-${key}`}>
              {t(`disputes.exceptions.typeGroup.${key}`)}
            </ToggleGroupItem>
          ))}
        </ToggleGroup>
      </div>

      {canClaim ? (
        <p className="mb-2 flex min-h-5 items-center gap-2 text-[13px] text-ink-3" role="status" data-testid="exceptions-selection">
          {mixedProviders ? (
            <>
              <TriangleAlert aria-hidden className="size-3.5 text-caution" />
              <span className="text-ink">{t('disputes.exceptions.mixedProviders')}</span>
            </>
          ) : picked.size > 0 ? (
            <>
              <span className="text-ink">{t('disputes.exceptions.picked', { count: picked.size })}</span>
              <Money minor={pickedRows.reduce((sum, row) => sum + (row.claimableMinor ?? 0), 0)} currency={pickedRows[0]?.currency ?? DEFAULT_CURRENCY} />
              <Button type="button" variant="ghost" size="xs" onClick={() => setPicked(new Map())}>
                {t('disputes.exceptions.clearPicked')}
              </Button>
            </>
          ) : (
            t('disputes.exceptions.pickHint')
          )}
        </p>
      ) : null}
      {createClaim.error ? <ClaimProblem error={createClaim.error} rows={pickedRows} /> : null}

      <DataTable<ExceptionDto>
        label={t('disputes.exceptions.tableLabel')}
        columns={columns}
        rows={rows}
        getRowId={(row) => row.id ?? ''}
        loading={list.isPending}
        error={list.error}
        onRetry={() => void list.refetch()}
        hasMore={list.hasNextPage}
        onLoadMore={() => void list.fetchNextPage()}
        loadingMore={list.isFetchingNextPage}
        onRowActivate={(row) => setDetail(row)}
        selectedRowId={detail?.id ?? null}
        rowTestId={(row) => `exceptions-row-${row.id}`}
        data-testid="exceptions-table"
        empty={{ icon: ShieldAlert, title: t('disputes.exceptions.emptyTitle'), description: t('disputes.exceptions.emptyDetail') }}
      />

      <ExceptionDrawer exception={detail} onClose={() => setDetail(null)} onChanged={(next) => setDetail(next)} />
    </div>
  )
}

/** 409 claim_lines_invalid lists the refused exceptions and why; show them by AWB. */
function ClaimProblem({ error, rows }: { error: unknown; rows: readonly ExceptionDto[] }) {
  const problem = toProblemError(error)
  const invalid = problem.member<{ exceptionId?: string; reason?: string }[]>('invalid') ?? []
  const byId = new Map(rows.map((row) => [row.id, row]))
  return (
    <ProblemAlert
      error={problem}
      className="mb-3"
      action={
        invalid.length > 0 ? (
          <ul className="list-disc ps-5 text-[13px] text-ink-2" data-testid="exceptions-claim-invalid">
            {invalid.map((item) => {
              const row = byId.get(item.exceptionId)
              return (
                <li key={`${item.exceptionId}:${item.reason}`}>
                  <span className="code-id">{row?.awb ?? item.exceptionId}</span>: {t('disputes.exceptions.invalidReason', { reason: item.reason ?? '' })}
                </li>
              )
            })}
          </ul>
        ) : undefined
      }
    />
  )
}

type ReasonAction = 'dismiss' | 'writeOff'

/** The detail of one exception, with dismiss and write-off request (each with a reason, If-Match on its version). */
function ExceptionDrawer({
  exception,
  onClose,
  onChanged,
}: {
  exception: ExceptionDto | null
  onClose: () => void
  onChanged: (exception: ExceptionDto) => void
}) {
  const session = useSession()
  const queryClient = useQueryClient()
  const [action, setAction] = useState<ReasonAction | null>(null)
  const [reason, setReason] = useState('')

  const run = useMutation({
    mutationFn: async ({ kind, text }: { kind: ReasonAction; text: string }) => {
      if (!exception?.id) throw new ProblemError({ status: -1, title: t('disputes.exceptions.notLoaded') })
      const version = exception.version ?? 0
      return kind === 'dismiss'
        ? disputesApi.dismissException(exception.id, version, text)
        : disputesApi.requestWriteOff(exception.id, version, text)
    },
    meta: { silentError: true },
    onSuccess: async (next, { kind }) => {
      toast.success(kind === 'dismiss' ? t('disputes.exceptions.dismissed') : t('disputes.exceptions.writeOffRequested'))
      if (next && typeof next === 'object' && next.id) onChanged(next)
      await queryClient.invalidateQueries({ queryKey: disputesKeys.all })
    },
  })

  if (!exception) return null
  const currency = exception.currency ?? DEFAULT_CURRENCY
  const state = exception.state
  const residual = exception.residualMinor ?? (exception.exposureMinor ?? 0) - (exception.recoveredMinor ?? 0) - (exception.writtenOffMinor ?? 0)
  const canDismiss = state === 'OPEN' && session.can('claims:manage')
  const canWriteOff = state !== undefined && WRITE_OFF_FROM.includes(state) && residual > 0 && session.can('writeoffs:request')

  const items: KeyValueItem[] = [
    { label: t('disputes.exceptions.field.state'), value: <StatusChip {...statusChipProps(EXCEPTION_STATUS, state)} /> },
    { label: t('disputes.exceptions.field.provider'), value: exception.providerCode ?? '' , mono: true },
    { label: t('disputes.exceptions.field.exposure'), value: <Money minor={exception.exposureMinor ?? 0} currency={currency} />, numeric: true },
    {
      label: t('disputes.exceptions.field.claimable'),
      value: <Money minor={exception.claimableMinor ?? 0} currency={currency} />,
      numeric: true,
      hint: exception.capped ? t('disputes.exceptions.cappedAt', { cap: formatCap(exception.liabilityCapMinor, currency) }) : undefined,
    },
    { label: t('disputes.exceptions.field.recovered'), value: <Money minor={exception.recoveredMinor ?? 0} currency={currency} />, numeric: true },
    { label: t('disputes.exceptions.field.writtenOff'), value: <Money minor={exception.writtenOffMinor ?? 0} currency={currency} />, numeric: true },
    { label: t('disputes.exceptions.field.residual'), value: <Money minor={residual} currency={currency} />, numeric: true },
    { label: t('disputes.exceptions.field.triggerDate'), value: <BusinessDate value={exception.triggerDate} /> },
    {
      label: t('disputes.exceptions.field.deadline'),
      value: <BusinessDate value={exception.deadlineDate} />,
      hint: deadlineMatters(exception) && exception.businessDaysToDeadline !== undefined ? formatDueIn(exception.businessDaysToDeadline) : undefined,
    },
    { label: t('disputes.exceptions.field.raisedOn'), value: <BusinessDate value={exception.raisedOn} /> },
  ]
  if (exception.liabilityRule) items.push({ label: t('disputes.exceptions.field.liabilityRule'), value: liabilityRuleLabel(exception.liabilityRule) })
  if (exception.claimId) {
    items.push({
      label: t('disputes.exceptions.field.claim'),
      value: (
        <Link to={claimPath(exception.claimId)} className="code-id underline-offset-2 hover:underline">
          {exception.claimNumber ?? exception.claimId}
        </Link>
      ),
    })
  }
  if (exception.expiredOn) items.push({ label: t('disputes.exceptions.field.expiredOn'), value: <BusinessDate value={exception.expiredOn} /> })
  if (exception.dismissalReason) items.push({ label: t('disputes.exceptions.field.dismissalReason'), value: <BidiText>{exception.dismissalReason}</BidiText> })
  if (exception.evidenceKey) items.push({ label: t('disputes.exceptions.field.evidenceKey'), value: exception.evidenceKey, mono: true })

  const open = (kind: ReasonAction) => {
    run.reset()
    setReason('')
    setAction(kind)
  }

  const confirm = async () => {
    const text = reason.trim()
    if (!text) throw new ProblemError({ status: 422, title: t('disputes.exceptions.reasonRequired') })
    if (!action) return
    await run.mutateAsync({ kind: action, text })
    onClose()
  }

  return (
    <>
      <Drawer
        open
        onOpenChange={(next) => {
          if (!next) onClose()
        }}
        eyebrow={[exception.providerCode, exception.awb].filter(Boolean).join(' · ')}
        title={exceptionTypeLabel(exception.type)}
        description={exception.summaryEn ? <BidiText>{exception.summaryEn}</BidiText> : undefined}
        data-testid="exceptions-detail"
        footer={
          <>
            {canDismiss ? (
              <Button type="button" variant="outline" data-testid="exceptions-dismiss" onClick={() => open('dismiss')}>
                {t('disputes.exceptions.dismiss')}
              </Button>
            ) : null}
            {canWriteOff ? (
              <Button type="button" variant="outline" data-testid="exceptions-request-write-off" onClick={() => open('writeOff')}>
                {t('disputes.exceptions.requestWriteOff')}
              </Button>
            ) : null}
            <Button type="button" variant="ghost" onClick={onClose}>
              {t('common.close')}
            </Button>
          </>
        }
      >
        {exception.summaryAr ? (
          <p lang="ar" dir="auto" className="mb-4 font-arabic text-[13px] text-ink-2">
            {exception.summaryAr}
          </p>
        ) : null}
        <KeyValue items={items} columns={2} />
      </Drawer>
      <ConfirmDialog
        open={action !== null}
        onOpenChange={(next) => {
          if (!next) setAction(null)
        }}
        title={action === 'writeOff' ? t('disputes.exceptions.writeOffTitle') : t('disputes.exceptions.dismissTitle')}
        description={action === 'writeOff' ? t('disputes.exceptions.writeOffDetail', { amount: formatCap(residual, currency) }) : t('disputes.exceptions.dismissDetail')}
        confirmLabel={action === 'writeOff' ? t('disputes.exceptions.requestWriteOff') : t('disputes.exceptions.dismiss')}
        tone={action === 'dismiss' ? 'danger' : 'default'}
        confirmTestId={action === 'writeOff' ? 'exceptions-write-off-confirm' : 'exceptions-dismiss-confirm'}
        onConfirm={confirm}
      >
        <div className="grid gap-1.5">
          <Label htmlFor="exception-reason">{t('disputes.exceptions.reason')}</Label>
          <Textarea
            id="exception-reason"
            data-testid="exceptions-reason"
            value={reason}
            maxLength={500}
            required
            onChange={(event) => setReason(event.target.value)}
          />
        </div>
      </ConfirmDialog>
    </>
  )
}
