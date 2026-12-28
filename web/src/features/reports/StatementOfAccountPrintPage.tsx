import { useQuery } from '@tanstack/react-query'
import type { ReactNode } from 'react'
import { useParams, useSearchParams } from 'react-router'
import { BidiText, Money, ProblemAlert } from '@/components/kit'
import { Bilingual, type PrintLanguage, PrintLanguageSwitch, PrintLayout } from '@/components/kit/PrintLayout'
import { Skeleton } from '@/components/ui/skeleton'
import { currentEntityQuery, statementOfAccountQuery } from '@/features/reports/api'
import type { StatementOfAccount } from '@/features/reports/api-types'
import { bucketLabel } from '@/features/reports/aging'
import { reportHref } from '@/features/reports/links'
import { rangeLabel } from '@/features/reports/period'
import { documentTypeLabel, partyName, statementTotals } from '@/features/reports/soa'
import { type MessageKey, t } from '@/i18n'
import { formatLocalDate, isLocalDate } from '@/lib/format'

const LANGS: readonly PrintLanguage[] = ['en', 'ar', 'bilingual']

function isPrintLanguage(value: string | null): value is PrintLanguage {
  return (LANGS as readonly string[]).includes(value ?? '')
}

/** A label in the document's language(s): English, Arabic, or both stacked. */
function Label({ lang, en, ar }: { lang: PrintLanguage; en: MessageKey; ar: MessageKey }) {
  if (lang === 'en') return <>{t(en)}</>
  if (lang === 'ar') return <>{t(ar)}</>
  return (
    <span className="inline-flex flex-col leading-tight">
      <span lang="en">{t(en)}</span>
      <span lang="ar" dir="rtl" className="font-arabic text-[8.5pt] text-ink-3">
        {t(ar)}
      </span>
    </span>
  )
}

/** Amounts stay left-to-right digits inside an Arabic document. */
function Amount({ minor, currency, strong, testId }: { minor: number; currency: string; strong?: boolean; testId?: string }) {
  return (
    <span dir="ltr" className="inline-block">
      <Money minor={minor} currency={currency} strong={strong} data-testid={testId} />
    </span>
  )
}

/**
 * Print view of a courier's statement of account (`/app/reports/statement-of-account/:partyId/print?from&to&lang`):
 * English, Arabic or bilingual (default), on the kit's PrintLayout. Same API answer as the screen.
 */
export function StatementOfAccountPrintPage() {
  const { partyId = '' } = useParams()
  const [params, setParams] = useSearchParams()
  const from = isLocalDate(params.get('from')) ? params.get('from') : null
  const to = isLocalDate(params.get('to')) ? params.get('to') : null
  const rawLang = params.get('lang')
  const lang: PrintLanguage = isPrintLanguage(rawLang) ? rawLang : 'bilingual'
  const statement = useQuery({ ...statementOfAccountQuery(partyId, from, to), enabled: partyId !== '' })
  const entity = useQuery(currentEntityQuery)

  const backTo = reportHref('soa', { partyId, from, to })
  const soa = statement.data
  const entityName = entity.data?.entity
  const documentTitle = soa
    ? t('reports.soa.print.documentTitle', { party: partyName(soa), from: soa.from, to: soa.to })
    : t('reports.soa.print.title')

  let body: ReactNode
  if (!partyId) body = <p>{t('reports.soa.print.missing')}</p>
  else if (statement.isPending) body = <Skeleton className="h-64 w-full bg-subtle" aria-hidden />
  else if (statement.isError || !soa) body = <ProblemAlert error={statement.error} title={t('reports.soa.loadError')} onRetry={() => void statement.refetch()} />
  else body = <PrintBody soa={soa} lang={lang} />

  return (
    <PrintLayout
      lang={lang}
      documentTitle={documentTitle}
      backTo={backTo}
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
      title={
        lang === 'bilingual' ? (
          <Bilingual en={t('reports.soa.print.title')} ar={t('reports.soa.print.titleAr')} />
        ) : lang === 'ar' ? (
          t('reports.soa.print.titleAr')
        ) : (
          t('reports.soa.print.title')
        )
      }
      issuer={
        entityName ? (
          <div className="space-y-0.5">
            {lang !== 'ar' && entityName.nameEn ? <p lang="en">{entityName.nameEn}</p> : null}
            {lang !== 'en' && entityName.nameAr ? (
              <p lang="ar" dir="rtl" className="font-arabic">
                {entityName.nameAr}
              </p>
            ) : null}
          </div>
        ) : null
      }
      meta={
        soa ? (
          <dl className="space-y-0.5" data-testid="reports-soa-print-meta">
            <div>
              <dt className="inline">
                <Label lang={lang} en="reports.soa.print.period" ar="reports.soa.print.periodAr" />
              </dt>{' '}
              <dd className="inline" dir="ltr">
                {lang === 'ar' ? `${soa.from} – ${soa.to}` : rangeLabel(soa.from, soa.to)}
              </dd>
            </div>
            <div>
              <dt className="inline">
                <Label lang={lang} en="reports.soa.print.currency" ar="reports.soa.print.currencyAr" />
              </dt>{' '}
              <dd className="inline">{soa.currency}</dd>
            </div>
          </dl>
        ) : null
      }
    >
      <div data-testid="reports-soa-print">{body}</div>
    </PrintLayout>
  )
}

function PrintBody({ soa, lang }: { soa: StatementOfAccount; lang: PrintLanguage }) {
  const totals = statementTotals(soa)
  const date = (value: string) => (lang === 'ar' ? value : formatLocalDate(value, 'short'))
  return (
    <>
      <div className="space-y-0.5">
        <p className="text-[9pt] text-ink-3">
          <Label lang={lang} en="reports.soa.print.party" ar="reports.soa.print.partyAr" />
        </p>
        <p className="font-semibold">
          {lang !== 'ar' ? <span lang="en">{soa.partyNameEn ?? partyName(soa)}</span> : null}
          {lang !== 'en' && soa.partyNameAr ? (
            <span lang="ar" dir="rtl" className="font-arabic ms-3">
              {soa.partyNameAr}
            </span>
          ) : null}
          {soa.partyCode ? <span className="code-id ms-3 text-[9pt] font-normal text-ink-3">{soa.partyCode}</span> : null}
        </p>
      </div>

      <table className="w-full border-collapse text-[9.5pt]">
        <thead>
          <tr className="border-b border-line-strong text-start align-bottom text-[8.5pt] text-ink-2">
            <th className="py-1 pe-2 text-start font-medium">
              <Label lang={lang} en="reports.soa.col.date" ar="reports.soa.print.dateAr" />
            </th>
            <th className="py-1 pe-2 text-start font-medium">
              <Label lang={lang} en="reports.soa.col.document" ar="reports.soa.print.documentAr" />
            </th>
            <th className="py-1 pe-2 text-start font-medium">
              <Label lang={lang} en="reports.soa.col.reference" ar="reports.soa.print.referenceAr" />
            </th>
            <th className="py-1 pe-2 text-start font-medium">
              <Label lang={lang} en="reports.soa.col.description" ar="reports.soa.print.descriptionAr" />
            </th>
            <th className="py-1 pe-2 text-end font-medium">
              <Label lang={lang} en="reports.soa.col.debit" ar="reports.soa.print.debitAr" />
            </th>
            <th className="py-1 pe-2 text-end font-medium">
              <Label lang={lang} en="reports.soa.col.credit" ar="reports.soa.print.creditAr" />
            </th>
            <th className="py-1 text-end font-medium">
              <Label lang={lang} en="reports.soa.col.balance" ar="reports.soa.print.balanceAr" />
            </th>
          </tr>
        </thead>
        <tbody>
          <tr className="border-b border-line">
            <td className="py-1 pe-2 tabular-nums">{date(soa.from)}</td>
            <td className="py-1 pe-2" colSpan={5}>
              <Label lang={lang} en="reports.soa.opening" ar="reports.soa.print.openingAr" />
            </td>
            <td className="py-1 text-end">
              <Amount minor={soa.openingBalanceMinor} currency={soa.currency} />
            </td>
          </tr>
          {soa.lines.map((line, index) => (
            <tr key={`${line.date}-${index}`} className="border-b border-line align-top" style={{ breakInside: 'avoid' }}>
              <td className="py-1 pe-2 whitespace-nowrap tabular-nums">{date(line.date)}</td>
              <td className="py-1 pe-2">{documentTypeLabel(line.documentType)}</td>
              <td className="code-id py-1 pe-2 text-[8.5pt]" dir="ltr">
                {line.documentRef ?? ''}
              </td>
              <td className="py-1 pe-2">
                <BidiText>{line.description ?? ''}</BidiText>
              </td>
              <td className="py-1 pe-2 text-end">{line.debitMinor ? <Amount minor={line.debitMinor} currency={soa.currency} /> : null}</td>
              <td className="py-1 pe-2 text-end">{line.creditMinor ? <Amount minor={line.creditMinor} currency={soa.currency} /> : null}</td>
              <td className="py-1 text-end">
                <Amount minor={line.balanceMinor} currency={soa.currency} />
              </td>
            </tr>
          ))}
        </tbody>
        <tfoot>
          <tr className="border-t border-line-strong font-medium">
            <td className="py-1 pe-2" colSpan={4}>
              <Label lang={lang} en="reports.soa.print.totals" ar="reports.soa.print.totalsAr" />
            </td>
            <td className="py-1 pe-2 text-end">
              <Amount minor={totals.debitMinor} currency={soa.currency} />
            </td>
            <td className="py-1 pe-2 text-end">
              <Amount minor={totals.creditMinor} currency={soa.currency} />
            </td>
            <td />
          </tr>
          <tr className="font-semibold">
            <td className="py-1 pe-2 tabular-nums">{date(soa.to)}</td>
            <td className="py-1 pe-2" colSpan={5}>
              <Label lang={lang} en="reports.soa.closing" ar="reports.soa.print.closingAr" />
            </td>
            <td className="py-1 text-end">
              <Amount minor={soa.closingBalanceMinor} currency={soa.currency} strong testId="reports-soa-print-closing" />
            </td>
          </tr>
        </tfoot>
      </table>

      {soa.aging && soa.aging.length > 0 ? (
        <div className="space-y-1">
          <p className="text-[9pt] text-ink-3">
            <Label lang={lang} en="reports.soa.aging" ar="reports.soa.print.agingAr" />
          </p>
          <ul className="flex flex-wrap gap-4 text-[9.5pt]">
            {soa.aging.map((bucket) => (
              <li key={bucket.key}>
                <span className="text-ink-3" dir="ltr">
                  {bucketLabel(bucket)}
                </span>{' '}
                <Amount minor={bucket.amountMinor} currency={soa.currency} />
              </li>
            ))}
          </ul>
        </div>
      ) : null}
    </>
  )
}
