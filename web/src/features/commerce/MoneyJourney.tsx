import { useQuery } from '@tanstack/react-query'
import { ArrowRight, ChevronDown, ChevronRight, CircleCheck, CircleDashed, CircleDot, CircleSlash } from 'lucide-react'
import { type ReactNode, useId, useState } from 'react'
import { Link } from 'react-router'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { CodeId } from '@/components/kit/CodeId'
import { Money } from '@/components/kit/Money'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { Button } from '@/components/ui/button'
import { Spinner } from '@/components/ui/spinner'
import { journalQuery, type JournalRef, type JourneyStep, type MoneyJourney, type Shipment, type StepState } from '@/features/commerce/api'
import { stepLink } from '@/features/commerce/journey-model'
import { EVENT_STATUS, MONEY_STATE, SHIPMENT_STATUS, STEP_STATE } from '@/features/commerce/statuses'
import { q } from '@/features/commerce/testids'
import { t, tOr } from '@/i18n'
import { formatDateTime } from '@/lib/format'
import { cn } from '@/lib/utils'

const STEP_ICONS: Record<StepState, typeof CircleCheck> = { DONE: CircleCheck, CURRENT: CircleDot, PENDING: CircleDashed, SKIPPED: CircleSlash }

/** One shipment's money journey: a vertical timeline, then COD changes, journals, open items, settlement, exceptions. */
export function ShipmentJourney({
  shipment,
  journey,
  loading,
  error,
  onRetry,
  firstJournals,
  firstItems,
}: {
  shipment: Shipment
  journey: MoneyJourney | undefined
  loading: boolean
  error: unknown
  onRetry: () => void
  firstJournals: Map<string, string>
  firstItems: Map<string, string>
}) {
  const headingId = useId()
  const currency = shipment.currency
  return (
    <article className="panel flex flex-col gap-4 p-4" aria-labelledby={headingId} data-testid={`order-shipment-${q(shipment.awb)}`}>
      <header className="flex flex-wrap items-center gap-2">
        <h3 id={headingId} className="text-sm font-semibold">
          {t('commerce.order.shipment', { awb: shipment.awb })}
        </h3>
        <span className="text-xs text-ink-3">{tOr(`commerce.kind.${shipment.kind}`, shipment.kind)}</span>
        <StatusChip {...statusChipProps(SHIPMENT_STATUS, shipment.status)} />
        <StatusChip {...statusChipProps(MONEY_STATE, shipment.moneyState)} data-testid={`order-money-state-${q(shipment.awb)}`} />
        {shipment.providerCode ? <span className="text-xs text-ink-2">{shipment.providerCode}</span> : null}
      </header>
      {loading ? (
        <p className="flex items-center gap-2 text-sm text-ink-2" role="status">
          <Spinner /> {t('commerce.journey.loading')}
        </p>
      ) : error || !journey ? (
        <ProblemAlert error={error} onRetry={onRetry} />
      ) : (
        <div className="grid gap-4 lg:grid-cols-[minmax(0,2fr)_minmax(0,3fr)]">
          <Timeline journey={journey} currency={currency} />
          <div className="flex min-w-0 flex-col gap-4">
            <HopsSection journey={journey} currency={currency} />
            <CodSection journey={journey} currency={currency} />
            <JournalsSection journey={journey} currency={currency} shipmentId={shipment.id} firstJournals={firstJournals} />
            <OpenItemsSection journey={journey} shipmentId={shipment.id} firstItems={firstItems} />
            <SettlementSection journey={journey} currency={currency} />
            <ExceptionsSection journey={journey} currency={currency} />
          </div>
        </div>
      )}
    </article>
  )
}

function Timeline({ journey, currency }: { journey: MoneyJourney; currency: string }) {
  return (
    <ol aria-label={t('commerce.journey.steps', { awb: journey.shipment.awb })} className="relative flex flex-col" data-testid={`order-steps-${q(journey.shipment.awb)}`}>
      {journey.steps.map((step, index) => (
        <TimelineStep key={`${step.stage}-${index}`} step={step} journey={journey} currency={currency} last={index === journey.steps.length - 1} />
      ))}
    </ol>
  )
}

function TimelineStep({ step, journey, currency, last }: { step: JourneyStep; journey: MoneyJourney; currency: string; last: boolean }) {
  const Icon = STEP_ICONS[step.state]
  const link = step.state === 'DONE' || step.state === 'CURRENT' ? stepLink(step, journey) : null
  const label = tOr(`commerce.stage.${step.stage}`, step.stage)
  const muted = step.state === 'PENDING' || step.state === 'SKIPPED'
  return (
    <li className="relative flex gap-3 pb-4 last:pb-0" data-stage={step.stage} data-state={step.state} data-testid={`order-step-${q(journey.shipment.awb)}-${q(step.stage)}`}>
      {!last ? <span aria-hidden className={cn('absolute start-[9px] top-5 bottom-0 w-px', step.state === 'DONE' ? 'bg-money-line' : 'bg-line')} /> : null}
      <Icon aria-hidden className={cn('relative z-1 mt-0.5 size-[19px] shrink-0 bg-surface', step.state === 'DONE' ? 'text-money' : step.state === 'CURRENT' ? 'text-ink' : 'text-ink-3')} />
      <div className="flex min-w-0 flex-1 flex-col gap-0.5">
        <div className="flex flex-wrap items-center gap-x-2 gap-y-0.5">
          {link ? (
            <Link to={link} className={cn('text-sm font-medium underline-offset-2 hover:underline', muted ? 'text-ink-3' : 'text-ink')}>
              {label}
            </Link>
          ) : (
            <span className={cn('text-sm font-medium', muted ? 'text-ink-3' : 'text-ink')}>{label}</span>
          )}
          <span className="sr-only">{t(STEP_STATE[step.state].label)}</span>
          {step.state === 'SKIPPED' || step.state === 'CURRENT' ? <span className="text-[11px] text-ink-3">{t(STEP_STATE[step.state].label)}</span> : null}
        </div>
        <div className="flex flex-wrap items-center gap-x-3 text-xs text-ink-2">
          {step.on ? <BusinessDate value={step.on} /> : null}
          {step.amountMinor !== undefined && step.amountMinor !== null ? <Money minor={step.amountMinor} currency={currency} /> : null}
          {step.reference ? <CodeId value={step.reference} /> : null}
        </div>
        {step.detail ? <BidiText className="text-xs text-ink-3">{step.detail}</BidiText> : null}
      </div>
    </li>
  )
}

function Block({ title, children, testId }: { title: string; children: ReactNode; testId?: string }) {
  const id = useId()
  return (
    <section aria-labelledby={id} className="flex flex-col gap-1.5" data-testid={testId}>
      <h4 id={id} className="text-xs font-semibold tracking-wide text-ink-2 uppercase">
        {title}
      </h4>
      {children}
    </section>
  )
}

/** The chain of the money after delivery (r2c 7.6): wallet or statement, capture, payout, bank. */
function HopsSection({ journey, currency }: { journey: MoneyJourney; currency: string }) {
  const hops = journey.hops ?? []
  if (hops.length === 0) return null
  return (
    <Block title={t('commerce.journey.hops')} testId="commerce-journey-hops">
      <ol className="flex flex-col divide-y divide-line text-sm">
        {hops.map((hop) => (
          <li key={hop.kind} data-testid={`commerce-journey-hop-${q(hop.kind ?? '')}`} className="flex flex-wrap items-center gap-x-3 gap-y-0.5 py-1">
            <span className="font-medium">{tOr(`commerce.hop.${hop.kind}`, hop.kind ?? '')}</span>
            <StatusChip {...statusChipProps(STEP_STATE, hop.state)} data-testid={`commerce-journey-hop-${q(hop.kind ?? '')}-state`} />
            {hop.on ? <BusinessDate value={hop.on} /> : null}
            {hop.amountMinor !== undefined && hop.amountMinor !== null ? <Money minor={hop.amountMinor} currency={currency} /> : null}
            {hop.reference ? <CodeId value={hop.reference} /> : null}
          </li>
        ))}
      </ol>
    </Block>
  )
}

function CodSection({ journey, currency }: { journey: MoneyJourney; currency: string }) {
  const shipment = journey.shipment
  return (
    <Block title={t('commerce.journey.codChanges')}>
      <dl className="grid grid-cols-[auto_1fr] gap-x-4 gap-y-0.5 text-sm">
        {journey.initialCodMinor !== undefined ? (
          <>
            <dt className="text-ink-3">{t('commerce.journey.initialCod')}</dt>
            <dd className="text-end">
              <Money minor={journey.initialCodMinor} currency={currency} />
            </dd>
          </>
        ) : null}
        {shipment.codDueMinor !== undefined ? (
          <>
            <dt className="text-ink-3">{t('commerce.journey.codDue')}</dt>
            <dd className="text-end">
              <Money minor={shipment.codDueMinor} currency={currency} strong />
            </dd>
          </>
        ) : null}
        {journey.refusalFeeMinor ? (
          <>
            <dt className="text-ink-3">{t('commerce.journey.refusalFee')}</dt>
            <dd className="text-end">
              <Money minor={journey.refusalFeeMinor} currency={currency} />
            </dd>
          </>
        ) : null}
        {journey.returnReason ? (
          <>
            <dt className="text-ink-3">{t('commerce.journey.returnReason')}</dt>
            <dd className="text-end">{journey.returnReason}</dd>
          </>
        ) : null}
      </dl>
      {journey.codChanges.length === 0 ? (
        <p className="text-xs text-ink-3">{t('commerce.journey.noCodChanges')}</p>
      ) : (
        <ul className="flex flex-col gap-0.5 text-sm">
          {journey.codChanges.map((change, index) => (
            <li key={change.seq ?? index} className="flex flex-wrap items-center gap-x-2">
              <span className="text-xs text-ink-3">{formatDateTime(change.changedAt)}</span>
              {change.oldMinor !== undefined ? <Money minor={change.oldMinor} currency={currency} showCurrency={false} /> : '—'}
              <ArrowRight aria-hidden className="size-3 text-ink-3 rtl:rotate-180" />
              {change.newMinor !== undefined ? <Money minor={change.newMinor} currency={currency} showCurrency={false} /> : '—'}
              <span className="text-xs text-ink-3">
                {change.source} · {change.beforeOutForDelivery ? t('commerce.journey.codBefore') : t('commerce.journey.codAfter')}
              </span>
              {change.reason ? <BidiText className="text-xs text-ink-2">{change.reason}</BidiText> : null}
            </li>
          ))}
        </ul>
      )}
    </Block>
  )
}

function JournalsSection({ journey, currency, shipmentId, firstJournals }: { journey: MoneyJourney; currency: string; shipmentId: string; firstJournals: Map<string, string> }) {
  const event = journey.businessEvent
  return (
    <Block title={t('commerce.journey.journals')}>
      {event ? (
        <p className="flex flex-wrap items-center gap-2 text-xs text-ink-2">
          {t('commerce.journey.event')}: <CodeId value={event.eventKey} />
          <StatusChip {...statusChipProps(EVENT_STATUS, event.status)} />
          {event.lastError ? <span className="text-negative">{event.lastError}</span> : null}
        </p>
      ) : null}
      {journey.journals.length === 0 ? (
        <p className="text-xs text-ink-3">{t('commerce.journey.noJournals')}</p>
      ) : (
        <ul className="flex flex-col divide-y divide-line rounded-md border border-line">
          {journey.journals.map((journal) => (
            <JournalRow key={journal.id} journal={journal} currency={currency} testId={firstJournals.get(journal.id) === shipmentId ? `order-journal-${journal.id}` : undefined} />
          ))}
        </ul>
      )}
    </Block>
  )
}

function JournalRow({ journal, currency, testId }: { journal: JournalRef; currency: string; testId: string | undefined }) {
  const [open, setOpen] = useState(false)
  const postingsId = useId()
  const detail = useQuery({ ...journalQuery(journal.id), enabled: open })
  return (
    <li className="flex flex-col gap-1 px-2 py-1.5 text-sm" data-testid={testId} data-journal-id={journal.id}>
      <div className="flex flex-wrap items-center gap-2">
        <Button variant="ghost" size="icon-xs" aria-expanded={open} aria-controls={postingsId} aria-label={open ? t('commerce.journey.hidePostings') : t('commerce.journey.showPostings')} onClick={() => setOpen((value) => !value)}>
          {open ? <ChevronDown aria-hidden /> : <ChevronRight aria-hidden className="rtl:rotate-180" />}
        </Button>
        <Link to={`/app/journals/${journal.id}`} className="font-mono text-xs font-medium underline-offset-2 hover:underline">
          {journal.number ?? journal.id.slice(0, 8)}
        </Link>
        <BusinessDate value={journal.documentDate} className="text-xs text-ink-2" />
        <span className="text-xs text-ink-3">
          {journal.sourceModule} · {journal.sourceType}
        </span>
        {journal.reversed ? <StatusChip tone="neutral" label={t('commerce.journey.reversed')} state="REVERSED" /> : null}
        {journal.late ? <StatusChip tone="caution" label={t('commerce.journey.late')} state="LATE" /> : null}
        {journal.itemAmountMinor !== undefined ? (
          <span className="ms-auto text-xs text-ink-3">
            {t('commerce.journey.journalAmount')} <Money minor={journal.itemAmountMinor} currency={currency} sign="always" />
          </span>
        ) : null}
      </div>
      {journal.description ? <BidiText className="ps-8 text-xs text-ink-2">{journal.description}</BidiText> : null}
      {open ? (
        <div id={postingsId} className="ps-8">
          {detail.isPending ? (
            <Spinner />
          ) : detail.error ? (
            <ProblemAlert error={detail.error} onRetry={() => void detail.refetch()} />
          ) : (
            <table className="w-full text-xs" data-testid={`order-postings-${journal.id}`}>
              <caption className="sr-only">{t('commerce.journey.postings', { number: journal.number ?? '' })}</caption>
              <thead>
                <tr className="text-ink-3">
                  <th scope="col" className="py-1 text-start font-medium">
                    {t('commerce.journey.col.account')}
                  </th>
                  <th scope="col" className="py-1 text-start font-medium">
                    {t('commerce.journey.col.item')}
                  </th>
                  <th scope="col" className="py-1 text-end font-medium">
                    {t('commerce.journey.col.debit')}
                  </th>
                  <th scope="col" className="py-1 text-end font-medium">
                    {t('commerce.journey.col.credit')}
                  </th>
                </tr>
              </thead>
              <tbody>
                {(detail.data?.lines ?? []).map((line) => (
                  <tr key={line.id ?? line.lineNo} className="border-t border-line">
                    <td className="py-1">
                      <span className="font-mono">{line.accountCode}</span> <BidiText className="text-ink-2">{line.accountNameEn ?? line.accountNameAr ?? ''}</BidiText>
                    </td>
                    <td className="py-1 font-mono text-ink-2">{line.openItemKey ?? ''}</td>
                    <td className="py-1 text-end">{line.debitMinor ? <Money minor={line.debitMinor} currency={line.functionalCurrency ?? currency} showCurrency={false} /> : ''}</td>
                    <td className="py-1 text-end">{line.creditMinor ? <Money minor={line.creditMinor} currency={line.functionalCurrency ?? currency} showCurrency={false} /> : ''}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>
      ) : null}
    </li>
  )
}

function OpenItemsSection({ journey, shipmentId, firstItems }: { journey: MoneyJourney; shipmentId: string; firstItems: Map<string, string> }) {
  return (
    <Block title={t('commerce.journey.openItems')}>
      {journey.openItems.length === 0 ? (
        <p className="text-xs text-ink-3">{t('commerce.journey.noOpenItems')}</p>
      ) : (
        <ul className="flex flex-col gap-1 text-sm">
          {journey.openItems.map((item) => {
            const first = firstItems.get(item.itemKey) === shipmentId
            return (
              <li key={item.itemKey} className="flex flex-wrap items-center gap-2" data-item-key={item.itemKey} data-open={item.closedOn ? 'false' : 'true'}>
                <CodeId value={item.itemKey} />
                <span className="text-xs text-ink-3">{item.accountCode}</span>
                <span className="text-xs text-ink-3">
                  {item.closedOn ? t('commerce.journey.openItemClosed', { date: item.closedOn }) : t('commerce.journey.openItemOpen', { date: item.openedOn })}
                </span>
                <span className="ms-auto flex items-center gap-1 text-xs text-ink-3">
                  {t('commerce.journey.balance')}
                  <Money minor={item.balanceMinor ?? 0} currency={item.currency} strong={!item.closedOn} data-testid={first ? `order-open-item-${q(item.itemKey)}` : undefined} />
                </span>
              </li>
            )
          })}
        </ul>
      )}
    </Block>
  )
}

function SettlementSection({ journey, currency }: { journey: MoneyJourney; currency: string }) {
  return (
    <Block title={t('commerce.journey.settlement')}>
      {journey.settlements.length === 0 ? (
        <p className="text-xs text-ink-3">{t('commerce.journey.noSettlement')}</p>
      ) : (
        <ul className="flex flex-col gap-1 text-sm">
          {journey.settlements.map((settlement) => (
            <li key={settlement.settlementLineId} className="flex flex-wrap items-center gap-2" data-testid={`order-settlement-${settlement.settlementLineId}`}>
              <Link to={`/app/statements/${settlement.statementId}`} className="font-mono text-xs underline-offset-2 hover:underline">
                {settlement.statementKey ?? settlement.statementId.slice(0, 8)}
              </Link>
              <StatusChip tone={settlement.status === 'POSTED' ? 'positive' : settlement.status === 'HELD' ? 'caution' : 'neutral'} label={tOr(`intake.settlementState.${settlement.status}`, settlement.status)} state={settlement.status} />
              {settlement.codCollectedMinor !== undefined ? (
                <span className="text-xs text-ink-3">
                  {t('commerce.journey.collected')} <Money minor={settlement.codCollectedMinor} currency={currency} />
                </span>
              ) : null}
              {settlement.varianceMinor ? (
                <span className="text-xs text-ink-3">
                  {t('commerce.journey.variance')} <Money minor={settlement.varianceMinor} currency={currency} sign="always" />
                </span>
              ) : null}
            </li>
          ))}
        </ul>
      )}
    </Block>
  )
}

function ExceptionsSection({ journey, currency }: { journey: MoneyJourney; currency: string }) {
  if (journey.exceptions.length === 0) return null
  return (
    <Block title={t('commerce.journey.exceptions')}>
      <ul className="flex flex-col gap-1 text-sm">
        {journey.exceptions.map((exception) => (
          <li key={exception.id} className="flex flex-wrap items-center gap-2" data-testid={`order-exception-${exception.id}`}>
            <span className="font-medium">{tOr(`disputes.type.${exception.type}`, exception.type)}</span>
            <StatusChip tone={exception.state === 'RECOVERED' || exception.state === 'CLOSED' ? 'positive' : exception.state === 'EXPIRED' ? 'negative' : 'caution'} label={tOr(`disputes.exceptionState.${exception.state}`, exception.state)} state={exception.state} />
            {exception.exposureMinor !== undefined ? (
              <span className="text-xs text-ink-3">
                {t('commerce.journey.exposure')} <Money minor={exception.exposureMinor} currency={currency} />
              </span>
            ) : null}
            {exception.deadlineDate ? (
              <span className="text-xs text-ink-3">
                {t('commerce.journey.deadline')} <BusinessDate value={exception.deadlineDate} />
              </span>
            ) : null}
            {exception.claimId ? (
              <Link to={`/app/claims/${exception.claimId}`} className="text-xs underline">
                {t('commerce.journey.openClaim')}
              </Link>
            ) : null}
          </li>
        ))}
      </ul>
    </Block>
  )
}
