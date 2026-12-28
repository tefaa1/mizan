import { CalendarDays, CalendarPlus, FlaskConical, Minus, Plus, RotateCcw } from 'lucide-react'
import { type FormEvent, useEffect, useId, useState } from 'react'
import { toast } from 'sonner'
import { useCurrentEntity } from '@/app/entity'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { ConfirmDialog } from '@/components/kit/ConfirmDialog'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { useShellActions } from '@/components/shell/shell-actions'
import { Button } from '@/components/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { Spinner } from '@/components/ui/spinner'
import { Tooltip, TooltipContent, TooltipTrigger } from '@/components/ui/tooltip'
import { useResetDemo } from '@/features/auth/hooks'
import { useSession } from '@/features/auth/session'
import { tenantDisplayName, tenantKindLabel } from '@/features/auth/types'
import { ADVANCE_MAX_BUSINESS_DAYS, ADVANCE_MIN_BUSINESS_DAYS } from '@/features/demo/api'
import { useAdvanceClock, useDemoClock } from '@/features/demo/hooks'
import { formatLocalDate, setEntityTimeZone, t } from '@/i18n'
import { cn } from '@/lib/utils'

/** Entity name and business date, inline in the header's context strip: every screen works "as of" this date. */
export function BusinessContext() {
  const { me } = useSession()
  const entity = useCurrentEntity()
  const clock = useDemoClock()
  const zone = clock.data?.entityTimeZone
  useEffect(() => {
    if (zone) setEntityTimeZone(zone)
  }, [zone])

  const name = entity.data?.name ?? tenantDisplayName(me.tenant.name)
  return (
    <div className="flex min-w-0 items-center gap-4 max-sm:gap-0">
      <span className="flex min-w-0 items-baseline gap-1.5">
        <span className="shrink-0 text-ink-3 max-sm:sr-only">{t('shell.header.entity')}</span>
        {entity.data?.code ? <span className="code-id shrink-0 text-ink-3 max-sm:sr-only">{entity.data.code}</span> : null}
        {/* On a phone the entity code alone stands in for the name (screen readers still hear the name). */}
        <span className={cn('truncate font-medium text-ink', entity.data?.code && 'max-sm:sr-only')} data-testid="entity-name" title={name}>
          {name}
        </span>
      </span>
      <Tooltip>
        <TooltipTrigger asChild>
          <span
            tabIndex={0}
            className="flex shrink-0 items-baseline gap-1.5 rounded-sm outline-none focus-visible:ring-2 focus-visible:ring-ring/40"
            data-testid="business-date"
            data-date={clock.data?.asOfDate}
          >
            <CalendarDays aria-hidden className="size-3.5 self-center text-ink-3 max-sm:hidden" />
            <span className="text-ink-3 max-md:sr-only">{t('shell.header.businessDate')}</span>
            <span className="font-medium text-ink">
              {clock.data ? <BusinessDate value={clock.data.asOfDate} format="weekday" /> : <span className="text-ink-3">{'\u2014'}</span>}
            </span>
          </span>
        </TooltipTrigger>
        <TooltipContent>{t('shell.header.businessDateTip', { zone: zone ?? '\u2014' })}</TooltipContent>
      </Tooltip>
    </div>
  )
}

/**
 * The honest label: this is a sandbox of a fictional company with simulated data (`data-testid="tenant-badge"`,
 * screen readers hear the sandbox and tenant too).
 */
export function SimulatedBadge() {
  const { me } = useSession()
  const tenant = tenantDisplayName(me.tenant.name)
  return (
    <Tooltip>
      <TooltipTrigger asChild>
        <span
          tabIndex={0}
          data-testid="tenant-badge"
          data-kind={me.tenant.kind}
          className="inline-flex h-5.5 shrink-0 items-center gap-1 rounded-sm border border-dashed border-ink-3 bg-surface px-1.5 text-[11px] font-medium text-ink-2 outline-none focus-visible:ring-2 focus-visible:ring-ring/40"
        >
          <FlaskConical aria-hidden className="size-3.5" />
          {t('shell.header.simulated')}
          <span className="sr-only"> ({t('shell.header.sandboxOf', { kind: tenantKindLabel(me.tenant.kind), tenant })})</span>
        </span>
      </TooltipTrigger>
      <TooltipContent className="max-w-72">{t('shell.header.simulatedTip', { tenant })}</TooltipContent>
    </Tooltip>
  )
}

/** Header buttons of the demo layer: "Advance" for demo:clock holders, "Reset demo" for everyone with demo:reset. */
export function DemoButtons() {
  const { can } = useSession()
  const { openAdvanceClock, openResetDemo } = useShellActions()
  return (
    <>
      {can('demo:clock') ? (
        <Button variant="outline" size="xs" onClick={openAdvanceClock} data-testid="advance-clock" aria-label={t('shell.clock.advanceLabel')} className="bg-surface">
          <CalendarPlus aria-hidden />
          <span className="max-sm:hidden">{t('shell.clock.advance')}</span>
        </Button>
      ) : null}
      {can('demo:reset') ? (
        <Button variant="outline" size="xs" onClick={openResetDemo} data-testid="reset-demo" className="bg-surface">
          <RotateCcw aria-hidden />
          <span className="max-sm:sr-only">{t('shell.reset.button')}</span>
        </Button>
      ) : null}
    </>
  )
}

type DialogProps = { open: boolean; onOpenChange: (open: boolean) => void }

/** Reset demo: a fresh clone of the seed, same persona. */
export function ResetDemoDialog({ open, onOpenChange }: DialogProps) {
  const reset = useResetDemo()
  return (
    <ConfirmDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t('shell.reset.title')}
      description={t('shell.reset.description')}
      confirmLabel={t('shell.reset.confirm')}
      tone="danger"
      icon={RotateCcw}
      confirmTestId="reset-demo-confirm"
      onConfirm={() => reset.mutateAsync()}
    />
  )
}

function clampDays(value: number): number {
  if (!Number.isFinite(value)) return ADVANCE_MIN_BUSINESS_DAYS
  return Math.min(ADVANCE_MAX_BUSINESS_DAYS, Math.max(ADVANCE_MIN_BUSINESS_DAYS, Math.round(value)))
}

/** "Advance N business days" (demo:clock, 1 to 30): moves the sandbox along the entity's business calendar. */
export function AdvanceClockDialog({ open, onOpenChange }: DialogProps) {
  const clock = useDemoClock()
  const advance = useAdvanceClock()
  const inputId = useId()
  const hintId = useId()
  const [text, setText] = useState('1')
  const days = clampDays(Number.parseInt(text, 10))
  const valid = /^\d+$/.test(text) && Number.parseInt(text, 10) === days

  const close = (next: boolean) => {
    if (!next) {
      advance.reset()
      setText('1')
    }
    onOpenChange(next)
  }
  const submit = (event: FormEvent) => {
    event.preventDefault()
    if (!valid || advance.isPending) return
    advance.mutate(days, {
      onSuccess: (next) => {
        toast.success(t('shell.clock.done', { date: next ? formatLocalDate(next.asOfDate, 'weekday') : '' }), { description: t('shell.clock.doneDetail') })
        close(false)
      },
    })
  }

  return (
    <Dialog open={open} onOpenChange={close}>
      <DialogContent className="sm:max-w-md" data-testid="advance-clock-dialog">
        <form onSubmit={submit} className="space-y-4">
          <DialogHeader>
            <DialogTitle>{t('shell.clock.title')}</DialogTitle>
            <DialogDescription>{t('shell.clock.description')}</DialogDescription>
          </DialogHeader>
          {clock.data ? (
            <p className="text-[13px] text-ink-2">
              {t('shell.clock.current', { date: formatLocalDate(clock.data.asOfDate, 'long') })}
              {clock.data.nextBusinessDay ? ` ${t('shell.clock.next', { date: formatLocalDate(clock.data.nextBusinessDay, 'long') })}` : null}
            </p>
          ) : null}
          <div className="space-y-1.5">
            <Label htmlFor={inputId}>{t('shell.clock.days')}</Label>
            <div className="flex items-center gap-1.5">
              <Button
                type="button"
                variant="outline"
                size="icon-sm"
                aria-label={t('shell.clock.fewer')}
                onClick={() => setText(String(clampDays(days - 1)))}
                disabled={days <= ADVANCE_MIN_BUSINESS_DAYS}
              >
                <Minus aria-hidden />
              </Button>
              <Input
                id={inputId}
                inputMode="numeric"
                value={text}
                onChange={(event) => setText(event.target.value.trim())}
                aria-describedby={hintId}
                aria-invalid={!valid || undefined}
                className={cn('h-8 w-20 text-center tabular-nums')}
                data-testid="advance-clock-days"
              />
              <Button
                type="button"
                variant="outline"
                size="icon-sm"
                aria-label={t('shell.clock.more')}
                onClick={() => setText(String(clampDays(days + 1)))}
                disabled={days >= ADVANCE_MAX_BUSINESS_DAYS}
              >
                <Plus aria-hidden />
              </Button>
            </div>
            <p id={hintId} className={cn('text-xs', valid ? 'text-ink-3' : 'text-negative')}>
              {t('shell.clock.range', { min: ADVANCE_MIN_BUSINESS_DAYS, max: ADVANCE_MAX_BUSINESS_DAYS })}
            </p>
          </div>
          {advance.isError ? <ProblemAlert error={advance.error} title={t('shell.clock.failed')} /> : null}
          <DialogFooter>
            <Button type="button" variant="ghost" onClick={() => close(false)}>
              {t('common.cancel')}
            </Button>
            <Button type="submit" disabled={!valid || advance.isPending} data-testid="advance-clock-submit">
              {advance.isPending ? <Spinner /> : <CalendarPlus aria-hidden />}
              {t('shell.clock.submit', { count: days })}
            </Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}
