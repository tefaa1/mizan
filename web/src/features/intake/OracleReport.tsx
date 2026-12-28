import { CircleCheck, CircleDashed, CircleX } from 'lucide-react'
import { Money } from '@/components/kit/Money'
import { Num } from '@/components/kit/Num'
import type { OracleReport, TotalCheck } from '@/features/intake/api'
import { codeLabel } from '@/features/intake/statuses'
import { t } from '@/i18n'
import { cn } from '@/lib/utils'

/** The entity's functional currency in R1 (EG01); used when a report carries no currency of its own. */
export const DEFAULT_CURRENCY = 'EGP'

function TotalValue({ check, value, currency }: { check: TotalCheck; value: number | undefined; currency: string }) {
  if (value === undefined || value === null) return <span className="text-ink-3">—</span>
  if (check.total === 'LINE_COUNT') return <Num value={value} />
  return <Money minor={value} currency={currency} showCurrency={false} />
}

/** Declared against computed totals, one row per total, with a word and an icon for the result (never colour alone). */
export function TotalsTable({ totals, currency = DEFAULT_CURRENCY, testId }: { totals: readonly TotalCheck[]; currency?: string; testId?: string }) {
  if (totals.length === 0) return null
  return (
    <table className="w-full text-sm" data-testid={testId}>
      <caption className="sr-only">{t('intake.imports.detail.totals')}</caption>
      <thead>
        <tr className="border-b border-line text-xs text-ink-3">
          <th scope="col" className="py-1.5 text-start font-medium">
            {t('intake.totals.col.total')}
          </th>
          <th scope="col" className="py-1.5 text-end font-medium">
            {t('intake.totals.col.declared')}
          </th>
          <th scope="col" className="py-1.5 text-end font-medium">
            {t('intake.totals.col.computed')}
          </th>
          <th scope="col" className="py-1.5 ps-3 text-start font-medium">
            {t('intake.totals.col.result')}
          </th>
        </tr>
      </thead>
      <tbody>
        {totals.map((check) => (
          <tr key={check.total} className="border-b border-line last:border-b-0" data-total={check.total} data-matches={check.matches ? 'true' : 'false'}>
            <th scope="row" className="py-1.5 text-start font-normal text-ink-2">
              {codeLabel('total', check.total)}
            </th>
            <td className="py-1.5 text-end">
              <TotalValue check={check} value={check.declared} currency={currency} />
            </td>
            <td className="py-1.5 text-end">
              <TotalValue check={check} value={check.computed} currency={currency} />
            </td>
            <td className={cn('py-1.5 ps-3', check.matches ? 'text-money' : 'text-negative')}>
              <span className="inline-flex items-center gap-1">
                {check.matches ? <CircleCheck aria-hidden className="size-3.5" /> : <CircleX aria-hidden className="size-3.5" />}
                {check.matches ? t('intake.totals.match') : t('intake.totals.mismatch')}
              </span>
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}

/** The oracle's tiers (which method applied, passed or failed, with its detail) and the totals it compared. */
export function OracleReportView({ report, currency }: { report: OracleReport; currency?: string }) {
  return (
    <div className="flex flex-col gap-3">
      {report.tiers && report.tiers.length > 0 ? (
        <ul className="flex flex-col gap-1.5" aria-label={t('intake.imports.detail.tiers')}>
          {report.tiers.map((tier) => {
            const Icon = !tier.applicable ? CircleDashed : tier.passed ? CircleCheck : CircleX
            const word = !tier.applicable ? t('intake.oracle.notApplicable') : tier.passed ? t('intake.oracle.passed') : t('intake.oracle.failedShort')
            return (
              <li key={tier.method} className="flex items-start gap-2 text-sm" data-method={tier.method}>
                <Icon aria-hidden className={cn('mt-0.5 size-4 shrink-0', !tier.applicable ? 'text-ink-3' : tier.passed ? 'text-money' : 'text-negative')} />
                <span className="min-w-0">
                  <span className="font-medium text-ink">{codeLabel('oracleBadge', tier.method)}</span>
                  <span className="text-ink-3"> · {word}</span>
                  {tier.detail ? <span className="block text-xs text-ink-3">{tier.detail}</span> : null}
                </span>
              </li>
            )
          })}
        </ul>
      ) : null}
      <TotalsTable totals={report.totals ?? []} currency={currency} />
      {report.identityRowsChecked ? (
        <p className="text-xs text-ink-3">
          {codeLabel('oracleMethod', 'ROW_IDENTITY')}: {report.identityRowsChecked - (report.identityRowsFailed ?? 0)} / {report.identityRowsChecked}
        </p>
      ) : null}
    </div>
  )
}
