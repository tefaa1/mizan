import { useQuery } from '@tanstack/react-query'
import { Bot, CalendarPlus, Trash2 } from 'lucide-react'
import { useState } from 'react'
import { Link } from 'react-router'
import { toast } from 'sonner'
import { z } from 'zod'
import { Form, FormActions, SubmitButton } from '@/components/form/Form'
import { DateField, TextField } from '@/components/form/fields'
import { useZodForm } from '@/components/form/use-zod-form'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { KeyValue } from '@/components/kit/KeyValue'
import { Money } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { defineStatuses, statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { Button } from '@/components/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from '@/components/ui/dialog'
import { Skeleton } from '@/components/ui/skeleton'
import { subjectLabel } from '@/features/approvals/subjects'
import { AiAdmin, useAiInstalled } from '@/features/ai/public'
import { useSession } from '@/features/auth/session'
import {
  type ApprovalPolicy,
  approvalRules,
  type CurrentEntity,
  currentEntitySettingsQuery,
  futureHolidays,
  type Holiday,
  type HolidayInput,
  ISO_WEEKDAYS,
  useSaveHolidays,
} from '@/features/settings/api'
import { t, tOr } from '@/i18n'
import { toProblemError } from '@/lib/api'
import { cn } from '@/lib/utils'

const GO_LIVE_STATUS = defineStatuses({
  NOT_STARTED: { tone: 'neutral', label: 'golive.state.NOT_STARTED' },
  IMPORTED: { tone: 'info', label: 'golive.state.IMPORTED' },
  TIED_OUT: { tone: 'progress', label: 'golive.state.TIED_OUT' },
  APPROVED: { tone: 'progress', label: 'golive.state.APPROVED' },
  POSTED: { tone: 'positive', label: 'golive.state.POSTED' },
})

/**
 * Screen 23: the entity (mode, currency, zone, cut-over), its business calendar (weekend days and holidays; an admin
 * can add or remove holidays after the business date), the approval matrix in force (read-only) and the AI flag,
 * with a link to screen 43 when the installation has AI (ADR-014).
 */
export function SettingsPage() {
  const entity = useQuery(currentEntitySettingsQuery)
  const data = entity.data?.data

  return (
    <div className="space-y-5">
      <PageHeader eyebrow={t('settings.eyebrow')} title={t('settings.settings.title')} description={t('settings.settings.summary')} />
      {entity.isPending ? (
        <Skeleton className="h-64 w-full" />
      ) : entity.error ? (
        <ProblemAlert error={entity.error} onRetry={() => void entity.refetch()} />
      ) : data ? (
        <>
          <EntitySection current={data} />
          <CalendarSection current={data} version={entity.data?.version} onStale={() => void entity.refetch()} />
          <MatrixSection policies={data.approvalMatrix ?? []} currency={data.entity?.functionalCurrency ?? 'EGP'} />
          <AiSection />
        </>
      ) : null}
    </div>
  )
}

function EntitySection({ current }: { current: CurrentEntity }) {
  const entity = current.entity
  if (!entity) return null
  return (
    <section className="panel space-y-3 p-4" aria-labelledby="settings-entity" data-testid="settings-entity">
      <h2 id="settings-entity" className="text-sm font-semibold">
        {t('settings.entity.title')}
      </h2>
      <KeyValue
        columns={3}
        items={[
          { label: t('settings.entity.code'), value: entity.code, mono: true },
          { label: t('settings.entity.nameEn'), value: <BidiText>{entity.nameEn}</BidiText> },
          {
            label: t('settings.entity.nameAr'),
            value: (
              <span lang="ar" dir="auto" className="font-arabic">
                {entity.nameAr}
              </span>
            ),
          },
          {
            label: t('settings.entity.mode'),
            value: <StatusChip tone="info" label={tOr(`settings.mode.${entity.mode}`, entity.mode ?? '')} state={entity.mode} data-testid="settings-mode" />,
            hint: entity.mode ? tOr(`settings.mode.${entity.mode}.hint`, '') : undefined,
          },
          { label: t('settings.entity.currency'), value: entity.functionalCurrency, mono: true },
          { label: t('settings.entity.timeZone'), value: entity.timeZone, mono: true },
          { label: t('settings.entity.countryPack'), value: entity.countryPack, mono: true },
          { label: t('settings.entity.cutOver'), value: entity.cutOverDate ? <BusinessDate value={entity.cutOverDate} /> : '—' },
          { label: t('settings.entity.openingPeriodEnd'), value: entity.openingPeriodEnd ? <BusinessDate value={entity.openingPeriodEnd} /> : '—' },
          {
            label: t('settings.entity.goLive'),
            value: (
              <Link to="/app/go-live" className="inline-flex underline-offset-2 hover:underline">
                <StatusChip {...statusChipProps(GO_LIVE_STATUS, entity.goLiveState)} />
              </Link>
            ),
          },
          { label: t('settings.entity.businessDate'), value: current.businessDate ? <BusinessDate value={current.businessDate} format="weekday" /> : '—' },
        ]}
      />
    </section>
  )
}

function CalendarSection({ current, version, onStale }: { current: CurrentEntity; version: string | undefined; onStale: () => void }) {
  const session = useSession()
  const canEdit = session.can('admin:settings')
  const calendar = current.calendar
  const weekend = new Set(calendar?.weekendDays ?? [])
  const holidays = [...(calendar?.holidays ?? [])].sort((a, b) => (a.date ?? '').localeCompare(b.date ?? ''))
  const businessDate = current.businessDate
  const save = useSaveHolidays()
  const [adding, setAdding] = useState(false)
  const entityId = current.entity?.id ?? ''

  const saveFuture = async (next: HolidayInput[]) => {
    try {
      await save.mutateAsync({ entityId, version, holidays: next })
      return true
    } catch (error) {
      const problem = toProblemError(error)
      if (problem.isStale) {
        toast.warning(t('settings.calendar.stale'))
        onStale()
        return false
      }
      throw problem
    }
  }

  const asInputs = (list: readonly Holiday[]): HolidayInput[] => list.map((holiday) => ({ date: holiday.date ?? '', nameEn: holiday.nameEn ?? '', nameAr: holiday.nameAr ?? '' }))

  const remove = async (holiday: Holiday) => {
    try {
      const ok = await saveFuture(asInputs(futureHolidays(holidays, businessDate).filter((item) => item.date !== holiday.date)))
      if (ok) toast.success(t('settings.calendar.removed'))
    } catch (error) {
      const problem = toProblemError(error)
      toast.error(problem.title, { description: problem.detail })
    }
  }

  return (
    <section className="panel space-y-4 p-4" aria-labelledby="settings-calendar" data-testid="settings-calendar">
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <h2 id="settings-calendar" className="text-sm font-semibold">
          {t('settings.calendar.title')}
          {calendar?.code ? <span className="code-id ms-2 text-xs font-normal text-ink-3">{calendar.code}</span> : null}
        </h2>
        {calendar?.nameEn ? <BidiText className="text-[13px] text-ink-2">{calendar.nameEn}</BidiText> : null}
      </div>
      <div>
        <h3 className="eyebrow mb-1.5">{t('settings.calendar.weekend')}</h3>
        <ul className="flex flex-wrap gap-1.5" data-testid="settings-weekend">
          {ISO_WEEKDAYS.map((day) => {
            const off = weekend.has(day)
            return (
              <li
                key={day}
                data-weekend={off}
                className={cn('rounded-md border px-2 py-1 text-xs', off ? 'border-line-strong bg-subtle font-medium text-ink' : 'border-line text-ink-3')}
              >
                {t(`settings.calendar.weekday.${day}`)}
                <span className="sr-only"> · {off ? t('settings.calendar.weekendDay') : t('settings.calendar.workDay')}</span>
              </li>
            )
          })}
        </ul>
      </div>
      <div>
        <div className="mb-1.5 flex items-center justify-between gap-2">
          <h3 className="eyebrow">{t('settings.calendar.holidays')}</h3>
          {canEdit ? (
            <Button size="sm" variant="outline" onClick={() => setAdding(true)} data-testid="settings-holiday-add">
              <CalendarPlus aria-hidden />
              {t('settings.calendar.add')}
            </Button>
          ) : null}
        </div>
        {holidays.length === 0 ? (
          <p className="text-[13px] text-ink-3">{t('settings.calendar.noHolidays')}</p>
        ) : (
          <table className="w-full text-[13px]" aria-label={t('settings.calendar.holidaysLabel')} data-testid="settings-holidays">
            <thead className="bg-subtle text-xs text-ink-2">
              <tr>
                <th scope="col" className="px-2 py-1.5 text-start font-medium">{t('settings.calendar.col.date')}</th>
                <th scope="col" className="px-2 py-1.5 text-start font-medium">{t('settings.calendar.col.name')}</th>
                <th scope="col" className="px-2 py-1.5 text-start font-medium">{t('settings.calendar.col.nameAr')}</th>
                <th scope="col" className="w-10 px-2 py-1.5">
                  <span className="sr-only">{t('settings.calendar.actions')}</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {holidays.map((holiday) => {
                const past = !!businessDate && (holiday.date ?? '') <= businessDate
                return (
                  <tr key={holiday.date} className="border-t border-line" data-testid={`settings-holiday-${holiday.date}`}>
                    <td className="px-2 py-1.5 whitespace-nowrap tabular-nums">
                      {holiday.date ? <BusinessDate value={holiday.date} format="weekday" /> : null}
                      {past ? <span className="ms-2 text-xs text-ink-3">{t('settings.calendar.past')}</span> : null}
                    </td>
                    <td className="px-2 py-1.5">
                      <BidiText>{holiday.nameEn}</BidiText>
                    </td>
                    <td className="px-2 py-1.5">
                      <span lang="ar" dir="auto" className="font-arabic">
                        {holiday.nameAr}
                      </span>
                    </td>
                    <td className="px-2 py-1.5 text-end">
                      {canEdit && !past ? (
                        <Button
                          variant="ghost"
                          size="icon-xs"
                          aria-label={t('settings.calendar.remove', { name: holiday.nameEn ?? holiday.date ?? '' })}
                          disabled={save.isPending}
                          onClick={() => void remove(holiday)}
                        >
                          <Trash2 aria-hidden />
                        </Button>
                      ) : null}
                    </td>
                  </tr>
                )
              })}
            </tbody>
          </table>
        )}
        {calendar?.verifyNote ? (
          <p className="mt-2 text-xs text-ink-3">
            <span className="font-medium text-ink-2">{t('settings.calendar.verifyNote')}: </span>
            <BidiText>{calendar.verifyNote}</BidiText>
          </p>
        ) : null}
      </div>
      <Dialog open={adding} onOpenChange={setAdding}>
        <DialogContent className="sm:max-w-md" data-testid="settings-holiday-dialog">
          <DialogHeader>
            <DialogTitle>{t('settings.calendar.addTitle')}</DialogTitle>
            <DialogDescription>{t('settings.calendar.addDescription')}</DialogDescription>
          </DialogHeader>
          {adding ? (
            <HolidayForm
              businessDate={businessDate}
              onCancel={() => setAdding(false)}
              onSubmit={async (holiday) => {
                const ok = await saveFuture([...asInputs(futureHolidays(holidays, businessDate)), holiday])
                if (ok) {
                  toast.success(t('settings.calendar.added'))
                  setAdding(false)
                }
              }}
            />
          ) : null}
        </DialogContent>
      </Dialog>
    </section>
  )
}

function localDate(day: Date): string {
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${day.getFullYear()}-${pad(day.getMonth() + 1)}-${pad(day.getDate())}`
}

function HolidayForm({ businessDate, onCancel, onSubmit }: { businessDate: string | undefined; onCancel: () => void; onSubmit: (holiday: HolidayInput) => Promise<void> }) {
  const required = t('settings.calendar.required')
  const schema = z.object({
    date: z
      .string({ error: required })
      .regex(/^\d{4}-\d{2}-\d{2}$/, { error: required })
      .refine((value) => !businessDate || value > businessDate, { error: t('settings.calendar.mustBeFuture', { date: businessDate ?? '' }) }),
    nameEn: z.string().trim().min(1, { error: required }).max(120),
    nameAr: z.string().trim().min(1, { error: required }).max(120),
  })
  const form = useZodForm(schema, { defaultValues: { date: '', nameEn: '', nameAr: '' } })
  return (
    <Form form={form} onSubmit={(values) => onSubmit(values)} data-testid="settings-holiday-form">
      <DateField<HolidayInput>
        name="date"
        label={t('settings.calendar.date')}
        required
        disabledDays={businessDate ? (day: Date) => localDate(day) <= businessDate : undefined}
      />
      <TextField<HolidayInput> name="nameEn" label={t('settings.calendar.nameEn')} required />
      <TextField<HolidayInput> name="nameAr" label={t('settings.calendar.nameArField')} required dir="auto" />
      <FormActions>
        <Button type="button" variant="ghost" onClick={onCancel}>
          {t('common.cancel')}
        </Button>
        <SubmitButton data-testid="settings-holiday-submit">{t('settings.calendar.save')}</SubmitButton>
      </FormActions>
    </Form>
  )
}

function MatrixSection({ policies, currency }: { policies: readonly ApprovalPolicy[]; currency: string }) {
  const sorted = [...policies].sort((a, b) => (a.subjectType ?? '').localeCompare(b.subjectType ?? ''))
  return (
    <section className="panel space-y-3 p-4" aria-labelledby="settings-matrix" data-testid="settings-matrix">
      <div>
        <h2 id="settings-matrix" className="text-sm font-semibold">
          {t('settings.matrix.title')}
        </h2>
        <p className="text-[13px] text-ink-2">{t('settings.matrix.summary')}</p>
      </div>
      {sorted.length === 0 ? (
        <p className="text-[13px] text-ink-3">{t('settings.matrix.none')}</p>
      ) : (
        <div className="overflow-x-auto">
          <table className="w-full min-w-[40rem] text-[13px]" aria-label={t('settings.matrix.label')}>
            <thead className="bg-subtle text-xs text-ink-2">
              <tr>
                <th scope="col" className="px-2 py-1.5 text-start font-medium">{t('settings.matrix.col.subject')}</th>
                <th scope="col" className="px-2 py-1.5 text-start font-medium">{t('settings.matrix.col.levels')}</th>
                <th scope="col" className="px-2 py-1.5 text-end font-medium">{t('settings.matrix.col.auto')}</th>
                <th scope="col" className="px-2 py-1.5 text-start font-medium">{t('settings.matrix.col.effective')}</th>
              </tr>
            </thead>
            <tbody>
              {sorted.map((policy) => {
                const rules = approvalRules(policy.rules)
                return (
                  <tr key={policy.policyId ?? policy.subjectType} className="border-t border-line align-top" data-testid={`settings-policy-${policy.subjectType}`}>
                    <td className="px-2 py-1.5 font-medium">{subjectLabel(policy.subjectType)}</td>
                    <td className="px-2 py-1.5">
                      <ol className="space-y-0.5">
                        {rules.levels.map((level) => (
                          <li key={level.level}>
                            {t('settings.matrix.level', { level: level.level })}{' '}
                            <span className="code-id">{level.permission}</span>
                            {level.maxAmountMinor !== null ? (
                              <span className="text-ink-3">
                                {' '}
                                · {t('settings.matrix.upTo')} <Money minor={level.maxAmountMinor} currency={currency} />
                              </span>
                            ) : null}
                          </li>
                        ))}
                      </ol>
                    </td>
                    <td className="px-2 py-1.5 text-end">
                      {rules.autoApproveCeilingMinor !== null ? <Money minor={rules.autoApproveCeilingMinor} currency={currency} /> : <span className="text-ink-3">{t('settings.matrix.never')}</span>}
                    </td>
                    <td className="px-2 py-1.5 whitespace-nowrap">{policy.effectiveFrom ? <BusinessDate value={policy.effectiveFrom} /> : '—'}</td>
                  </tr>
                )
              })}
            </tbody>
          </table>
        </div>
      )}
    </section>
  )
}

/** AI is off in R1 (ADR-014): stated as a fact, with no switch (no element carries data-ai-control). */
function AiSection() {
  const installed = useAiInstalled()
  return (
    <section className="panel flex flex-wrap items-start gap-3 p-4" aria-labelledby="settings-ai" data-testid="settings-ai">
      <Bot aria-hidden className="mt-0.5 size-5 text-ink-3" />
      <div className="min-w-0 flex-1">
        <h2 id="settings-ai" className="flex items-center gap-2 text-sm font-semibold">
          {t('settings.ai.title')}
          <StatusChip tone="neutral" label={t(installed ? 'settings.ai.available' : 'settings.ai.state')} state={installed ? 'AVAILABLE' : 'OFF'} data-testid="settings-ai-state" />
        </h2>
        <p className="mt-1 text-[13px] text-ink-2">{t(installed ? 'settings.ai.descriptionOn' : 'settings.ai.description')}</p>
        <AiAdmin permission="ai:read" className="mt-2">
          <Link to="/app/ai" data-testid="settings-ai-link" className="text-[13px] underline underline-offset-2">
            {t('settings.ai.link')}
          </Link>
        </AiAdmin>
      </div>
    </section>
  )
}
