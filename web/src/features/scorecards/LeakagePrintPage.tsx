import { useQuery } from '@tanstack/react-query'
import { useSearchParams } from 'react-router'
import { Bilingual, Money, type PrintLanguage, PrintLanguageSwitch, PrintLayout, ProblemAlert } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { type LeakageRow, providerReportQuery, rowsOf, sumBy } from '@/features/scorecards/api'
import { t } from '@/i18n'

const LANGS: readonly PrintLanguage[] = ['en', 'ar', 'bilingual']

/** Print view of the leakage report (`/app/print/reports/leakage?lang=`), r2a 8 screen 32. */
export function LeakagePrintPage() {
  const [params, setParams] = useSearchParams()
  const raw = params.get('lang')
  const lang: PrintLanguage = (LANGS as readonly string[]).includes(raw ?? '') ? (raw as PrintLanguage) : 'bilingual'
  const query = useQuery(providerReportQuery('LEAKAGE'))
  const rows = rowsOf<LeakageRow>(query.data)
  const currency = rows[0]?.currency ?? ''
  const titleEn = t('scorecards.print.title')
  const titleAr = t('scorecards.print.titleAr')
  return (
    <PrintLayout
      lang={lang}
      documentTitle={titleEn}
      backTo="/app/scorecards?tab=leakage"
      toolbar={
        <PrintLanguageSwitch
          value={lang}
          onChange={(next) =>
            setParams(
              (current) => {
                const search = new URLSearchParams(current)
                search.set('lang', next)
                return search
              },
              { replace: true },
            )
          }
        />
      }
      title={lang === 'bilingual' ? <Bilingual en={titleEn} ar={titleAr} /> : lang === 'ar' ? titleAr : titleEn}
    >
      <div data-testid="scorecards-leakage-print">
        {query.isPending ? (
          <Skeleton className="h-48 w-full bg-subtle" aria-hidden />
        ) : query.isError ? (
          <ProblemAlert error={query.error} title={t('scorecards.loadError')} />
        ) : (
          <table className="w-full border-collapse text-[9.5pt] tabular-nums">
            <thead>
              <tr className="border-b border-line-strong">
                <th className="py-1 text-start">{t('scorecards.col.provider')}</th>
                <th className="py-1 text-start">{t('scorecards.col.period')}</th>
                <th className="py-1 text-end">{t('scorecards.col.exceptions')}</th>
                <th className="py-1 text-end">{t('scorecards.col.exposure')}</th>
                <th className="py-1 text-end">{t('scorecards.col.claimable')}</th>
                <th className="py-1 text-end">{t('scorecards.col.recovered')}</th>
                <th className="py-1 text-end">{t('scorecards.col.writtenOff')}</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((row) => (
                <tr key={`${row.providerCode}-${row.period}`} className="border-b border-line">
                  <td className="py-1">{row.providerCode}</td>
                  <td className="py-1" dir="ltr">{row.period}</td>
                  <td className="py-1 text-end">{row.exceptionCount}</td>
                  <td className="py-1 text-end" dir="ltr"><Money minor={row.exposureMinor} currency={row.currency} showCurrency={false} /></td>
                  <td className="py-1 text-end" dir="ltr"><Money minor={row.claimableMinor} currency={row.currency} showCurrency={false} /></td>
                  <td className="py-1 text-end" dir="ltr"><Money minor={row.recoveredMinor} currency={row.currency} showCurrency={false} /></td>
                  <td className="py-1 text-end" dir="ltr"><Money minor={row.writtenOffMinor} currency={row.currency} showCurrency={false} /></td>
                </tr>
              ))}
              <tr className="font-semibold">
                <td className="pt-2" colSpan={2}>{t('scorecards.total')}</td>
                <td className="pt-2 text-end">{sumBy(rows, (r) => r.exceptionCount)}</td>
                <td className="pt-2 text-end" dir="ltr"><Money minor={sumBy(rows, (r) => r.exposureMinor)} currency={currency} showCurrency={false} /></td>
                <td className="pt-2 text-end" dir="ltr"><Money minor={sumBy(rows, (r) => r.claimableMinor)} currency={currency} showCurrency={false} /></td>
                <td className="pt-2 text-end" dir="ltr"><Money minor={sumBy(rows, (r) => r.recoveredMinor)} currency={currency} showCurrency={false} /></td>
                <td className="pt-2 text-end" dir="ltr"><Money minor={sumBy(rows, (r) => r.writtenOffMinor)} currency={currency} showCurrency={false} /></td>
              </tr>
            </tbody>
          </table>
        )}
      </div>
    </PrintLayout>
  )
}
