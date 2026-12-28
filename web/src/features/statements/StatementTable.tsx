import { Fragment, useState } from 'react'
import { Money } from '@/components/kit'
import type { FinancialStatement, FsAmounts } from '@/features/statements/api'
import { t } from '@/i18n'

type Lang = 'en' | 'ar' | 'bilingual'

function name(item: { nameEn: string; nameAr: string }, lang: Lang) {
  if (lang === 'ar') return item.nameAr
  if (lang === 'en') return item.nameEn
  return (
    <span className="inline-flex flex-col leading-tight">
      <span lang="en">{item.nameEn}</span>
      <span lang="ar" dir="rtl" className="font-arabic text-[0.85em] text-ink-3">
        {item.nameAr}
      </span>
    </span>
  )
}

function Cell({ value, currency, strong }: { value: number | null | undefined; currency: string; strong?: boolean }) {
  if (value === null || value === undefined) return <span className="text-ink-3">—</span>
  return (
    <span dir="ltr" className="inline-block">
      <Money minor={value} currency={currency} showCurrency={false} strong={strong} />
    </span>
  )
}

/**
 * The statement's sections and lines with current and comparative amounts. On screen a line expands to its accounts
 * (drill-down of `reporting.v_report_line_account`); the print view shows the lines only.
 */
export function StatementTable({ statement, lang = 'en', drill = false }: { statement: FinancialStatement; lang?: Lang; drill?: boolean }) {
  const [open, setOpen] = useState<string | null>(null)
  const currency = statement.currency ?? ''
  const comparative = (statement.columns ?? []).some((column) => column.key === 'comparative')
  const amounts = (a: FsAmounts | null | undefined, strong?: boolean) => (
    <>
      <td className="py-1 text-end tabular-nums">
        <Cell value={a?.current} currency={currency} strong={strong} />
      </td>
      {comparative ? (
        <td className="py-1 text-end tabular-nums text-ink-2">
          <Cell value={a?.comparative} currency={currency} strong={strong} />
        </td>
      ) : null}
    </>
  )
  return (
    <table className="w-full border-collapse text-[13px]" data-testid="statements-table">
      <thead>
        <tr className="border-b border-line text-ink-3">
          <th className="py-1 text-start font-medium">{t('statements.line')}</th>
          <th className="py-1 text-end font-medium">
            {statement.columns?.[0] ? `${statement.columns[0].fromPeriodCode}${statement.columns[0].fromPeriodCode !== statement.columns[0].toPeriodCode ? ` – ${statement.columns[0].toPeriodCode}` : ''}` : t('statements.current')}
          </th>
          {comparative ? (
            <th className="py-1 text-end font-medium">
              {statement.columns?.[1] ? `${statement.columns[1].fromPeriodCode}${statement.columns[1].fromPeriodCode !== statement.columns[1].toPeriodCode ? ` – ${statement.columns[1].toPeriodCode}` : ''}` : t('statements.comparative')}
            </th>
          ) : null}
        </tr>
      </thead>
      <tbody>
        {(statement.sections ?? []).map((section) => (
          <Fragment key={section.code}>
            <tr>
              <th colSpan={comparative ? 3 : 2} className="pt-3 pb-1 text-start font-semibold text-ink">
                {name(section, lang)}
              </th>
            </tr>
            {section.lines.map((line) => (
              <Fragment key={line.code}>
                <tr className="border-b border-line/60" data-testid={`statements-line-${line.code}`} data-minor={line.amounts.current}>
                  <td className="py-1 ps-3">
                    {drill && line.accounts.length > 0 ? (
                      <button
                        type="button"
                        className="text-start underline-offset-2 hover:underline"
                        aria-expanded={open === line.code}
                        onClick={() => setOpen(open === line.code ? null : line.code)}
                        data-testid={`statements-drill-${line.code}`}
                      >
                        {name(line, lang)}
                      </button>
                    ) : (
                      name(line, lang)
                    )}
                  </td>
                  {amounts(line.amounts)}
                </tr>
                {drill && open === line.code ? (
                  <tr>
                    <td colSpan={comparative ? 3 : 2} className="bg-subtle px-6 py-2 text-xs text-ink-2" data-testid={`statements-accounts-${line.code}`}>
                      <span className="me-2 font-medium">{t('statements.accounts')}:</span>
                      {line.accounts.map((account) => `${account.code} ${account.nameEn}`).join(' · ')}
                    </td>
                  </tr>
                ) : null}
              </Fragment>
            ))}
            {section.subtotal ? (
              <tr className="border-b border-line-strong font-medium" data-testid={`statements-subtotal-${section.code}`}>
                <td className="py-1">{t('statements.subtotal')}</td>
                {amounts(section.subtotal, true)}
              </tr>
            ) : null}
          </Fragment>
        ))}
        {statement.totals?.netIncome ? (
          <tr className="font-semibold">
            <td className="pt-3">{lang === 'ar' ? t('statements.print.netIncomeAr') : t('statements.netIncome')}</td>
            <td className="pt-3 text-end tabular-nums" data-testid="statements-net-income" data-minor={statement.totals.netIncome.current}>
              <Cell value={statement.totals.netIncome.current} currency={currency} strong />
            </td>
            {comparative ? (
              <td className="pt-3 text-end tabular-nums">
                <Cell value={statement.totals.netIncome.comparative} currency={currency} strong />
              </td>
            ) : null}
          </tr>
        ) : null}
        {statement.totals?.assets ? (
          <>
            <tr className="font-semibold">
              <td className="pt-3">{t('statements.assets')}</td>
              {amounts(statement.totals.assets, true)}
            </tr>
            <tr className="font-semibold">
              <td>{t('statements.liabilitiesAndEquity')}</td>
              {amounts(statement.totals.liabilitiesAndEquity, true)}
            </tr>
          </>
        ) : null}
      </tbody>
    </table>
  )
}
