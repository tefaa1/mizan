import { useQuery } from '@tanstack/react-query'
import { useParams, useSearchParams } from 'react-router'
import { Bilingual, type PrintLanguage, PrintLanguageSwitch, PrintLayout, ProblemAlert } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { type CompareMode, financialStatementQuery, type StatementKind } from '@/features/statements/api'
import { StatementTable } from '@/features/statements/StatementTable'
import { t } from '@/i18n'

const LANGS: readonly PrintLanguage[] = ['en', 'ar', 'bilingual']
const KINDS: readonly StatementKind[] = ['PL', 'BS', 'CF']

/**
 * Print view of a financial statement (`/app/print/financial-statements/:statement?periodId|fromPeriodId&toPeriodId
 * &compare&lang`), English, Arabic (right-to-left) or bilingual, on the kit's PrintLayout.
 */
export function FinancialStatementPrintPage() {
  const { statement: raw = 'PL' } = useParams()
  const statement: StatementKind = (KINDS as readonly string[]).includes(raw.toUpperCase()) ? (raw.toUpperCase() as StatementKind) : 'PL'
  const [params, setParams] = useSearchParams()
  const rawLang = params.get('lang')
  const lang: PrintLanguage = (LANGS as readonly string[]).includes(rawLang ?? '') ? (rawLang as PrintLanguage) : 'en'
  const toPeriodId = params.get('periodId') ?? params.get('toPeriodId')
  const query = useQuery(
    financialStatementQuery({
      statement,
      fromPeriodId: params.get('fromPeriodId'),
      toPeriodId,
      compare: (params.get('compare') as CompareMode | null) ?? 'NONE',
      lang,
    }),
  )
  const data = query.data
  const titleEn = t(`statements.print.title.${statement}`)
  const titleAr = t(`statements.print.titleAr.${statement}`)
  const column = data?.columns?.[0]
  const range = column ? (column.fromPeriodCode === column.toPeriodCode ? column.toPeriodCode : `${column.fromPeriodCode} – ${column.toPeriodCode}`) : ''

  return (
    <PrintLayout
      lang={lang}
      documentTitle={`${titleEn} ${range}`}
      backTo={`/app/financial-statements?tab=${statement.toLowerCase()}`}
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
      title={<span data-testid="statements-print-title">{lang === 'bilingual' ? <Bilingual en={titleEn} ar={titleAr} /> : lang === 'ar' ? titleAr : titleEn}</span>}
      issuer={
        data?.entity ? (
          <div className="space-y-0.5">
            {lang !== 'ar' ? <p lang="en">{data.entity.nameEn}</p> : null}
            {lang !== 'en' ? (
              <p lang="ar" dir="rtl" className="font-arabic">
                {data.entity.nameAr}
              </p>
            ) : null}
          </div>
        ) : null
      }
      meta={
        data ? (
          <dl className="space-y-0.5">
            <div>
              <dt className="inline">{lang === 'ar' ? t('statements.print.periodAr') : t('statements.period')}</dt>{' '}
              <dd className="inline" dir="ltr">
                {range}
              </dd>
            </div>
            <div>
              <dt className="inline">{lang === 'ar' ? t('statements.print.currencyAr') : t('statements.print.currency')}</dt>{' '}
              <dd className="inline">{data.currency}</dd>
            </div>
          </dl>
        ) : null
      }
    >
      <div data-testid="statements-print">
        {query.isPending ? (
          <Skeleton className="h-64 w-full bg-subtle" aria-hidden />
        ) : query.isError || !data ? (
          <ProblemAlert error={query.error} title={t('statements.loadError')} />
        ) : (
          <>
            {statement === 'BS' ? <p className="sr-only" data-testid="statements-balanced" data-balanced={String(Boolean(data.balanced))} /> : null}
            <StatementTable statement={data} lang={lang} />
          </>
        )}
      </div>
    </PrintLayout>
  )
}
