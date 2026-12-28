import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Circle, CircleCheck, CircleDot, Download, FileText, HandCoins, Scale, Send, Stamp } from 'lucide-react'
import { useMemo, useState } from 'react'
import { Link, useParams } from 'react-router'
import { toast } from 'sonner'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { CodeId } from '@/components/kit/CodeId'
import { ConfirmDialog } from '@/components/kit/ConfirmDialog'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { EmptyState } from '@/components/kit/EmptyState'
import { KeyValue } from '@/components/kit/KeyValue'
import { Money, MoneyCell } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { useSession } from '@/features/auth/session'
import { useDemoClock } from '@/features/demo/hooks'
import { formatMoney, t } from '@/i18n'
import { ProblemError, toProblemError } from '@/lib/api'
import { cn } from '@/lib/utils'
import {
  type ClaimDto,
  type ClaimLineDto,
  claimQuery,
  disputesApi,
  disputesKeys,
  type EvidenceDigits,
  evidenceCsvPath,
  evidencePagePath,
  providerContractQuery,
  type RecoveryDto,
} from './api'
import { type LiabilityRule, liabilityRuleFor } from './liability'
import { RecoveryDrawer } from './RecoveryDrawer'
import {
  CLAIM_STATUS,
  CLAIM_STEPS,
  DECISION_STATUS,
  exceptionTypeLabel,
  liabilityRuleLabel,
  RECOVERY_STATUS,
  recoveryKindsFor,
  stepIndexOf,
} from './statuses'

const SELECT_CLASS =
  'h-8 rounded-lg border border-input bg-transparent px-2 text-sm outline-none focus-visible:border-ring focus-visible:ring-3 focus-visible:ring-ring/50'

function isClaim(value: unknown, id: string | undefined): value is ClaimDto {
  return Boolean(value && typeof value === 'object' && (value as ClaimDto).id === id && Array.isArray((value as ClaimDto).lines))
}

/** Commands on the claim answer the claim: show it at once, then refetch everything that depends on it. */
function useClaimCommand<V>(claimId: string, run: (variables: V) => Promise<unknown>, done: (variables: V) => string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: run,
    meta: { silentError: true },
    onSuccess: async (result, variables) => {
      if (isClaim(result, claimId)) queryClient.setQueryData(disputesKeys.claim(claimId), result)
      toast.success(done(variables))
      await queryClient.invalidateQueries({ queryKey: disputesKeys.all })
    },
  })
}

const STEP_DATES: Record<(typeof CLAIM_STEPS)[number], keyof ClaimDto> = {
  DRAFT: 'createdOn',
  SUBMITTED: 'submittedOn',
  ACKNOWLEDGED: 'acknowledgedOn',
  RESPONDED: 'respondedOn',
  SETTLED: 'settledOn',
  CLOSED: 'closedOn',
}

/** The claim's progress: done steps with their dates, the current one marked aria-current="step". */
function ClaimStepper({ claim }: { claim: ClaimDto }) {
  const current = stepIndexOf(claim.state)
  const finished = claim.state === 'CLOSED'
  return (
    <ol aria-label={t('disputes.claim.progress')} className="panel flex flex-wrap items-stretch gap-0 overflow-hidden p-0" data-testid="claim-stepper">
      {CLAIM_STEPS.map((step, index) => {
        const done = index < current || (finished && index === current)
        const active = index === current && !finished
        const Icon = done ? CircleCheck : active ? CircleDot : Circle
        const date = claim[STEP_DATES[step]] as string | undefined
        return (
          <li
            key={step}
            data-step={step}
            data-done={done || undefined}
            aria-current={index === current ? 'step' : undefined}
            className={cn(
              'flex min-w-36 flex-1 items-start gap-2 border-e border-line px-3 py-2.5 last:border-e-0',
              active && 'bg-subtle',
            )}
          >
            <Icon aria-hidden className={cn('mt-0.5 size-4 shrink-0', done ? 'text-money' : active ? 'text-ink' : 'text-ink-3')} />
            <span className="min-w-0">
              <span className={cn('block text-[13px] font-medium', done || active ? 'text-ink' : 'text-ink-3')}>{t(`disputes.claimState.${step}`)}</span>
              {date ? <BusinessDate value={date} format="short" className="text-xs text-ink-3" /> : <span className="block text-xs text-ink-3">{' '}</span>}
            </span>
          </li>
        )
      })}
    </ol>
  )
}

function LiabilityCell({ line, rule, currency }: { line: ClaimLineDto; rule: LiabilityRule | undefined; currency: string }) {
  const cap = line.liabilityCapMinor ?? rule?.capMinor
  return (
    <span className="flex min-w-0 flex-col leading-tight" data-testid={`claim-line-liability-${line.exceptionId}`} data-rule={rule?.rule}>
      <span className="truncate">{rule ? liabilityRuleLabel(rule.rule) : t('disputes.claim.ruleUnknown')}</span>
      {cap !== undefined ? <span className="truncate text-xs text-ink-3">{t('disputes.claim.capOf', { cap: formatMoney(cap, currency) })}</span> : null}
    </span>
  )
}

/**
 * Screen 15 (PRODUCT 10.4): one claim. Lines with exposure, claimable and the contract's liability rule; the state
 * stepper; submit (evidence pack and CSV to the simulated outbox), the courier's acknowledgement, the imported response
 * per line, recoveries with their allocation, and the finance manager's acceptance of a rejection.
 */
export function ClaimPage() {
  const { id = '' } = useParams()
  const session = useSession()
  const clock = useDemoClock()
  const businessDate = clock.data?.asOfDate
  const claimQ = useQuery(claimQuery(id))
  const claim = claimQ.data
  const providerId = claim?.providerPartyId ?? ''
  const contract = useQuery({ ...providerContractQuery(providerId), enabled: providerId !== '' })
  const [digits, setDigits] = useState<EvidenceDigits>('LATIN')
  const [acknowledging, setAcknowledging] = useState(false)
  const [recording, setRecording] = useState(false)

  const version = claim?.version ?? 0
  const submit = useClaimCommand(id, () => disputesApi.submitClaim(id, version, digits), () => t('disputes.claim.submitted'))
  const acceptRejection = useClaimCommand(
    id,
    (exceptionId: string) => disputesApi.acceptRejection(id, version, exceptionId),
    () => t('disputes.claim.rejectionAccepted'),
  )
  const lastError = submit.error ?? acceptRejection.error

  const currency = claim?.currency ?? 'EGP'
  const terms = contract.data?.terms
  const canManage = session.can('claims:manage')
  const canAcceptRejection = session.can('claims:accept-rejection')

  const columns = useMemo<DataTableColumn<ClaimLineDto>[]>(
    () => [
      { id: 'lineNo', header: t('disputes.claim.col.lineNo'), width: 52, numeric: true, cell: (line) => line.lineNo },
      { id: 'awb', header: t('disputes.claim.col.awb'), width: 140, cell: (line) => (line.awb ? <CodeId value={line.awb} /> : null) },
      { id: 'type', header: t('disputes.claim.col.type'), minWidth: 170, cell: (line) => exceptionTypeLabel(line.exceptionType) },
      {
        id: 'exposure',
        header: t('disputes.claim.col.exposure'),
        numeric: true,
        width: 130,
        cell: (line) => <MoneyCell minor={line.exposureMinor ?? 0} currency={currency} />,
      },
      {
        id: 'claimable',
        header: t('disputes.claim.col.claimable'),
        numeric: true,
        width: 150,
        cell: (line) => (
          <span className="flex items-center justify-end gap-1">
            {line.capped ? (
              <span className="inline-flex text-caution" title={t('disputes.claim.capped')}>
                <Scale aria-hidden className="size-3.5" />
                <span className="sr-only">{t('disputes.claim.capped')}</span>
              </span>
            ) : null}
            <Money minor={line.claimedMinor ?? 0} currency={currency} data-testid={`claim-line-claimable-${line.exceptionId}`} />
          </span>
        ),
      },
      {
        id: 'liability',
        header: t('disputes.claim.col.liability'),
        minWidth: 180,
        cell: (line) => <LiabilityCell line={line} rule={liabilityRuleFor(terms, line.exceptionType)} currency={currency} />,
      },
      {
        id: 'decision',
        header: t('disputes.claim.col.decision'),
        width: 210,
        cell: (line) => (
          <span className="flex min-w-0 items-center gap-1.5">
            <StatusChip {...statusChipProps(DECISION_STATUS, line.decision ?? 'NONE')} data-testid={`claim-line-decision-${line.exceptionId}`} />
            {line.reasonCode ? <CodeId value={line.reasonCode} className="truncate text-xs" /> : null}
          </span>
        ),
      },
      {
        id: 'accepted',
        header: t('disputes.claim.col.accepted'),
        numeric: true,
        width: 130,
        cell: (line) => (line.decision ? <MoneyCell minor={line.acceptedMinor ?? 0} currency={currency} /> : null),
      },
      {
        id: 'recovered',
        header: t('disputes.claim.col.recovered'),
        numeric: true,
        width: 130,
        cell: (line) => <MoneyCell minor={line.recoveredMinor ?? 0} currency={currency} emphasis="auto" />,
      },
      {
        id: 'action',
        header: t('disputes.claim.col.action'),
        width: 190,
        cell: (line) => {
          if (line.released) return <span className="text-xs text-ink-3">{t('disputes.claim.released', { how: line.released })}</span>
          if (line.rejectionAcceptedOn) {
            return (
              <span className="text-xs text-ink-3" data-testid={`claim-rejection-accepted-${line.exceptionId}`}>
                {t('disputes.claim.rejectionAcceptedOn', { date: line.rejectionAcceptedOn })}
              </span>
            )
          }
          const refused = line.decision === 'REJECTED' || line.decision === 'PARTIAL'
          if (!refused) return null
          if (!canAcceptRejection) return <span className="text-xs text-ink-3">{t('disputes.claim.awaitingManager')}</span>
          return (
            <Button
              type="button"
              variant="outline"
              size="xs"
              data-testid={`claim-accept-rejection-${line.exceptionId}`}
              disabled={acceptRejection.isPending}
              onClick={() => acceptRejection.mutate(line.exceptionId ?? '')}
            >
              {t('disputes.claim.acceptRejection')}
            </Button>
          )
        },
      },
    ],
    [currency, terms, canAcceptRejection, acceptRejection],
  )

  if (claimQ.isPending) {
    return (
      <div aria-busy="true">
        <PageHeader title={t('disputes.claim.title')} description={t('common.loading')} />
      </div>
    )
  }
  if (claimQ.error || !claim) {
    const problem = toProblemError(claimQ.error)
    return (
      <div>
        <PageHeader title={t('disputes.claim.title')} />
        {problem.isNotFound ? (
          <EmptyState
            icon={FileText}
            title={t('disputes.claim.notFound')}
            action={
              <Button variant="outline" asChild>
                <Link to="/app/exceptions">{t('disputes.claim.backToExceptions')}</Link>
              </Button>
            }
          />
        ) : (
          <ProblemAlert error={problem} onRetry={() => void claimQ.refetch()} />
        )}
      </div>
    )
  }

  const state = claim.state
  const lines = claim.lines ?? []
  const recoveries = claim.recoveries ?? []
  const outstanding = (claim.acceptedMinor ?? 0) - (claim.recoveredMinor ?? 0)
  const canSubmit = canManage && state === 'DRAFT'
  const canAcknowledge = canManage && (state === 'SUBMITTED' || state === 'ESCALATED')
  const canRecord = canManage && recoveryKindsFor(state).length > 0

  return (
    <div>
      <PageHeader
        eyebrow={t('disputes.claim.eyebrow', { provider: claim.providerCode ?? '' })}
        title={claim.number ?? t('disputes.claim.title')}
        meta={
          <>
            <StatusChip {...statusChipProps(CLAIM_STATUS, state)} size="md" data-testid="claim-state" />
            {claim.providerNameEn ? <BidiText className="text-ink">{claim.providerNameEn}</BidiText> : null}
            {claim.providerNameAr ? (
              <span lang="ar" dir="auto" className="font-arabic text-ink-2">
                {claim.providerNameAr}
              </span>
            ) : null}
            {claim.periodStart && claim.periodEnd ? (
              <span className="text-ink-3">
                {t('disputes.claim.period')} <BusinessDate value={claim.periodStart} format="short" /> – <BusinessDate value={claim.periodEnd} format="short" />
              </span>
            ) : null}
          </>
        }
        actions={
          <>
            <Button variant="outline" asChild>
              <Link to={evidencePagePath(id)} target="_blank" rel="noopener" data-testid="claim-evidence-pack">
                <FileText aria-hidden />
                {t('disputes.claim.evidencePack')}
                <span className="sr-only">{t('disputes.claim.newTab')}</span>
              </Link>
            </Button>
            <Button variant="outline" asChild>
              <a href={evidenceCsvPath(id)} download data-testid="claim-download-csv">
                <Download aria-hidden />
                {t('disputes.claim.downloadCsv')}
              </a>
            </Button>
            {canSubmit ? (
              <>
                <label className="sr-only" htmlFor="claim-digits">
                  {t('disputes.claim.digits')}
                </label>
                <select
                  id="claim-digits"
                  className={SELECT_CLASS}
                  value={digits}
                  data-testid="claim-digits"
                  onChange={(event) => setDigits(event.target.value as EvidenceDigits)}
                >
                  <option value="LATIN">{t('disputes.claim.digitsLatin')}</option>
                  <option value="ARABIC_INDIC">{t('disputes.claim.digitsArabic')}</option>
                </select>
                <Button
                  type="button"
                  data-testid="claim-submit"
                  disabled={submit.isPending}
                  aria-busy={submit.isPending || undefined}
                  onClick={() => submit.mutate(undefined)}
                >
                  <Send aria-hidden className="rtl:-scale-x-100" />
                  {t('disputes.claim.submit')}
                </Button>
              </>
            ) : null}
            {canAcknowledge ? (
              <Button type="button" data-testid="claim-acknowledge" onClick={() => setAcknowledging(true)}>
                <Stamp aria-hidden />
                {t('disputes.claim.acknowledge')}
              </Button>
            ) : null}
            {canRecord ? (
              <Button type="button" data-testid="claim-record-recovery" onClick={() => setRecording(true)}>
                <HandCoins aria-hidden />
                {t('disputes.claim.recordRecovery')}
              </Button>
            ) : null}
          </>
        }
      />

      {lastError ? <ProblemAlert error={lastError} className="mb-4" /> : null}

      <div className="mb-5 grid gap-4">
        <ClaimStepper claim={claim} />
        {state === 'NEGOTIATING' || state === 'ESCALATED' || state === 'WITHDRAWN' ? (
          <p className="text-[13px] text-ink-2" data-testid="claim-side-state">
            {t(`disputes.claim.sideState.${state}`)}
          </p>
        ) : null}
        <div className="panel p-4">
          <KeyValue
            columns={3}
            items={[
              { label: t('disputes.claim.totals.claimable'), value: <Money minor={claim.claimableMinor ?? 0} currency={currency} strong data-testid="claim-total-claimable" />, numeric: true },
              { label: t('disputes.claim.totals.accepted'), value: <Money minor={claim.acceptedMinor ?? 0} currency={currency} data-testid="claim-total-accepted" />, numeric: true },
              {
                label: t('disputes.claim.totals.recovered'),
                value: <Money minor={claim.recoveredMinor ?? 0} currency={currency} emphasis="money" data-testid="claim-total-recovered" />,
                numeric: true,
              },
              { label: t('disputes.claim.totals.outstanding'), value: <Money minor={outstanding} currency={currency} data-testid="claim-total-outstanding" />, numeric: true },
              { label: t('disputes.claim.totals.responseDue'), value: claim.responseDueOn ? <BusinessDate value={claim.responseDueOn} /> : t('disputes.claim.notSent') },
              {
                label: t('disputes.claim.totals.reference'),
                value: claim.providerReference ? <CodeId value={claim.providerReference} /> : t('disputes.claim.noReference'),
              },
              { label: t('disputes.claim.totals.recipient'), value: claim.recipientEmail ? <BidiText>{claim.recipientEmail}</BidiText> : '' },
            ]}
          />
        </div>
      </div>

      <section aria-labelledby="claim-lines-heading" className="mb-6">
        <h2 id="claim-lines-heading" className="mb-2 text-sm font-semibold text-ink">
          {t('disputes.claim.lines')}
        </h2>
        <DataTable<ClaimLineDto>
          label={t('disputes.claim.lines')}
          columns={columns}
          rows={lines}
          getRowId={(line) => line.exceptionId ?? String(line.lineNo)}
          rowTestId={(line) => `claim-line-${line.exceptionId}`}
          maxHeight={420}
          data-testid="claim-lines"
          totals={{
            awb: t('disputes.claim.total'),
            exposure: <MoneyCell minor={lines.reduce((sum, line) => sum + (line.exposureMinor ?? 0), 0)} currency={currency} strong />,
            claimable: <MoneyCell minor={claim.claimableMinor ?? lines.reduce((sum, line) => sum + (line.claimedMinor ?? 0), 0)} currency={currency} strong />,
            accepted: <MoneyCell minor={claim.acceptedMinor ?? 0} currency={currency} strong />,
            recovered: <MoneyCell minor={claim.recoveredMinor ?? 0} currency={currency} strong />,
          }}
          empty={{ title: t('disputes.claim.noLines') }}
        />
      </section>

      <section aria-labelledby="claim-recoveries-heading">
        <h2 id="claim-recoveries-heading" className="mb-2 text-sm font-semibold text-ink">
          {t('disputes.claim.recoveries')}
        </h2>
        <RecoveriesTable recoveries={recoveries} currency={currency} />
      </section>

      {acknowledging ? (
        <AcknowledgeDialog claim={claim} businessDate={businessDate} onClose={() => setAcknowledging(false)} />
      ) : null}
      {recording ? <RecoveryDrawer claim={claim} businessDate={businessDate} onClose={() => setRecording(false)} /> : null}
    </div>
  )
}

function RecoveriesTable({ recoveries, currency }: { recoveries: readonly RecoveryDto[]; currency: string }) {
  const columns: DataTableColumn<RecoveryDto>[] = [
    { id: 'kind', header: t('disputes.recovery.col.kind'), width: 170, cell: (row) => (row.kind ? t(`disputes.recoveryKind.${row.kind}`) : '') },
    { id: 'number', header: t('disputes.recovery.col.number'), width: 180, cell: (row) => (row.documentNumber ? <CodeId value={row.documentNumber} /> : null) },
    { id: 'date', header: t('disputes.recovery.col.date'), width: 120, cell: (row) => <BusinessDate value={row.documentDate} format="short" /> },
    { id: 'net', header: t('disputes.recovery.col.net'), numeric: true, width: 130, cell: (row) => <MoneyCell minor={row.netMinor ?? 0} currency={row.currency ?? currency} /> },
    { id: 'vat', header: t('disputes.recovery.col.vat'), numeric: true, width: 110, cell: (row) => <MoneyCell minor={row.vatMinor ?? 0} currency={row.currency ?? currency} /> },
    { id: 'amount', header: t('disputes.recovery.col.amount'), numeric: true, width: 140, cell: (row) => <MoneyCell minor={row.amountMinor ?? 0} currency={row.currency ?? currency} strong /> },
    {
      id: 'allocated',
      header: t('disputes.recovery.col.allocated'),
      numeric: true,
      width: 140,
      cell: (row) => <MoneyCell minor={row.allocatedMinor ?? 0} currency={row.currency ?? currency} emphasis="auto" />,
    },
    { id: 'state', header: t('disputes.recovery.col.state'), width: 160, cell: (row) => <StatusChip {...statusChipProps(RECOVERY_STATUS, row.state)} data-testid={`claim-recovery-state-${row.id}`} /> },
    {
      id: 'allocations',
      header: t('disputes.recovery.col.allocations'),
      minWidth: 200,
      cell: (row) => {
        const list = (row.allocations?.length ? row.allocations : row.proposedAllocations) ?? []
        const text = list.map((item) => `${item.awb ?? item.exceptionId} ${formatMoney(item.amountMinor ?? 0, row.currency ?? currency, { display: 'none' })}`).join(' · ')
        return (
          <span className="truncate text-xs text-ink-2" title={text}>
            {text}
          </span>
        )
      },
    },
  ]
  return (
    <DataTable<RecoveryDto>
      label={t('disputes.claim.recoveries')}
      columns={columns}
      rows={recoveries}
      getRowId={(row) => row.id ?? `${row.kind}:${row.documentNumber}`}
      rowTestId={(row) => `claim-recovery-${row.id}`}
      maxHeight={300}
      data-testid="claim-recoveries"
      empty={{ icon: HandCoins, title: t('disputes.claim.noRecoveries'), description: t('disputes.claim.noRecoveriesDetail') }}
    />
  )
}

/** The courier's acknowledgement: its ticket reference and the date it came (submitted date .. business date). */
function AcknowledgeDialog({ claim, businessDate, onClose }: { claim: ClaimDto; businessDate: string | undefined; onClose: () => void }) {
  const id = claim.id ?? ''
  const [reference, setReference] = useState('')
  const [date, setDate] = useState(businessDate ?? claim.submittedOn ?? '')
  const acknowledge = useClaimCommand(
    id,
    (request: { acknowledgedOn: string; providerReference: string }) => disputesApi.acknowledgeClaim(id, claim.version ?? 0, request),
    () => t('disputes.claim.acknowledged'),
  )

  const confirm = async () => {
    const providerReference = reference.trim()
    if (!providerReference) throw new ProblemError({ status: 422, title: t('disputes.claim.referenceRequired') })
    if (!date) throw new ProblemError({ status: 422, title: t('disputes.claim.dateRequired') })
    await acknowledge.mutateAsync({ acknowledgedOn: date, providerReference })
  }

  return (
    <ConfirmDialog
      open
      onOpenChange={(next) => {
        if (!next) onClose()
      }}
      title={t('disputes.claim.acknowledgeTitle')}
      description={t('disputes.claim.acknowledgeDetail', { provider: claim.providerNameEn ?? claim.providerCode ?? '' })}
      confirmLabel={t('disputes.claim.acknowledgeConfirm')}
      confirmTestId="claim-acknowledge-confirm"
      icon={Stamp}
      onConfirm={confirm}
    >
      <div className="grid gap-3">
        <div className="grid gap-1.5">
          <Label htmlFor="claim-acknowledge-reference">{t('disputes.claim.providerReference')}</Label>
          <Input
            id="claim-acknowledge-reference"
            data-testid="claim-acknowledge-reference"
            value={reference}
            autoComplete="off"
            spellCheck={false}
            className="font-mono"
            onChange={(event) => setReference(event.target.value)}
          />
        </div>
        <div className="grid gap-1.5">
          <Label htmlFor="claim-acknowledge-date">{t('disputes.claim.acknowledgedOn')}</Label>
          <Input
            id="claim-acknowledge-date"
            type="date"
            data-testid="claim-acknowledge-date"
            value={date}
            min={claim.submittedOn}
            max={businessDate}
            onChange={(event) => setDate(event.target.value)}
          />
        </div>
      </div>
    </ConfirmDialog>
  )
}
