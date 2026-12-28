import { useQuery } from '@tanstack/react-query'
import { Download, ExternalLink } from 'lucide-react'
import { type ReactNode, useState } from 'react'
import { useParams } from 'react-router'
import { useCurrentEntity } from '@/app/entity'
import { CodeId } from '@/components/kit/CodeId'
import { EmptyState } from '@/components/kit/EmptyState'
import { Money } from '@/components/kit/Money'
import { Bilingual, type PrintLanguage, PrintLanguageSwitch, PrintLayout } from '@/components/kit/PrintLayout'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { Button } from '@/components/ui/button'
import { formatLocalDate, formatMoney, t } from '@/i18n'
import { cn } from '@/lib/utils'
import { type ClaimDto, type ClaimLineDto, claimPath, claimQuery, type EvidenceDigits, evidenceCsvPath, evidencePackApiPath, providerContractQuery } from './api'
import { claimWindowFor, liabilityRuleFor } from './liability'
import { exceptionTypeLabel, exceptionTypeLabelAr, liabilityRuleLabel, liabilityRuleLabelAr } from './statuses'

const ARABIC_DATE = new Map<EvidenceDigits, Intl.DateTimeFormat>()

/** "2 ديسمبر 2026" (or with Arabic-Indic digits when the claim asks for them). */
function arabicDate(value: string | undefined, digits: EvidenceDigits): string {
  if (!value) return '—'
  let format = ARABIC_DATE.get(digits)
  if (!format) {
    format = new Intl.DateTimeFormat(`ar-EG-u-nu-${digits === 'ARABIC_INDIC' ? 'arab' : 'latn'}`, { day: 'numeric', month: 'long', year: 'numeric', timeZone: 'UTC' })
    ARABIC_DATE.set(digits, format)
  }
  const date = new Date(`${value}T00:00:00Z`)
  return Number.isNaN(date.getTime()) ? value : format.format(date)
}

/** One passage in the document's language(s): English, Arabic, or both side by side. */
function Passage({ lang, en, ar, className }: { lang: PrintLanguage; en: ReactNode; ar: ReactNode; className?: string }) {
  if (lang === 'en') return <div className={className}>{en}</div>
  if (lang === 'ar') return <div className={className}>{ar}</div>
  return <Bilingual en={en} ar={ar} className={className} />
}

/** A table heading cell in the document's language(s). */
function Heading({ lang, en, ar, numeric }: { lang: PrintLanguage; en: string; ar: string; numeric?: boolean }) {
  return (
    <th scope="col" className={cn('border-b border-line-strong px-1.5 py-1 align-bottom font-semibold', numeric ? 'text-end' : 'text-start')}>
      {lang === 'ar' ? null : <span className="block">{en}</span>}
      {lang === 'en' ? null : (
        <span lang="ar" dir="auto" className={cn('block font-arabic font-medium', lang === 'bilingual' && 'text-ink-2')}>
          {ar}
        </span>
      )}
    </th>
  )
}

function TypeCell({ lang, line }: { lang: PrintLanguage; line: ClaimLineDto }) {
  return (
    <>
      {lang === 'ar' ? null : <span className="block">{exceptionTypeLabel(line.exceptionType)}</span>}
      {lang === 'en' ? null : (
        <span lang="ar" dir="auto" className="block font-arabic text-ink-2">
          {exceptionTypeLabelAr(line.exceptionType)}
        </span>
      )}
    </>
  )
}

/**
 * Screen 16 (PRODUCT 10.4): the claim's evidence pack as a printable document in English, Arabic or both (the default,
 * as sent to Egyptian couriers). Built from the claim (lines, caps, totals) and the provider's contract (liability rules,
 * claim windows, response time). The CSV of the same lines downloads from the API; the stored HTML that went out with
 * the claim e-mail opens from the toolbar.
 */
export function EvidencePackPage() {
  const { id = '' } = useParams()
  const [lang, setLang] = useState<PrintLanguage>('bilingual')
  const claimQ = useQuery(claimQuery(id))
  const claim = claimQ.data
  const providerId = claim?.providerPartyId ?? ''
  const contract = useQuery({ ...providerContractQuery(providerId), enabled: providerId !== '' })
  const entity = useCurrentEntity()

  const title = (
    <>
      {lang === 'ar' ? null : t('disputes.evidence.title')}
      {lang === 'en' ? null : (
        <span lang="ar" dir="rtl" className={lang === 'bilingual' ? 'bidi-isolate block font-arabic text-[12pt] font-medium text-ink-2' : 'font-arabic'}>
          {t('disputes.evidence.titleAr')}
        </span>
      )}
    </>
  )

  const toolbar = (
    <>
      <PrintLanguageSwitch value={lang} onChange={setLang} />
      <Button variant="outline" size="sm" asChild>
        <a href={evidenceCsvPath(id)} download data-testid="evidence-download-csv">
          <Download aria-hidden />
          {t('disputes.evidence.csv')}
        </a>
      </Button>
      {claim?.evidencePackDocumentId ? (
        <Button variant="ghost" size="sm" asChild>
          <a href={evidencePackApiPath(id, claim.digits)} target="_blank" rel="noopener" data-testid="evidence-sent-document">
            <ExternalLink aria-hidden />
            {t('disputes.evidence.sentDocument')}
            <span className="sr-only">{t('disputes.claim.newTab')}</span>
          </a>
        </Button>
      ) : null}
    </>
  )

  const entityName = entity.data?.name
  const entityNameAr = entity.data?.nameAr

  return (
    <PrintLayout
      lang={lang}
      title={title}
      documentTitle={`${t('disputes.evidence.title')} ${claim?.number ?? id}`}
      backTo={claimPath(id)}
      toolbar={toolbar}
      issuer={
        entityName || entityNameAr ? (
          <>
            {lang === 'ar' || !entityName ? null : <span className="block">{entityName}</span>}
            {lang === 'en' || !entityNameAr ? null : (
              <span lang="ar" dir="auto" className="block font-arabic">
                {entityNameAr}
              </span>
            )}
          </>
        ) : undefined
      }
      meta={claim ? <DocumentFacts claim={claim} lang={lang} /> : undefined}
    >
      <div data-testid="evidence-pack" data-state={claim?.state} className="space-y-5">
        {claimQ.isPending ? <p className="text-ink-3">{t('common.loading')}</p> : null}
        {claimQ.error ? (
          <div lang="en" dir="ltr" className="print:hidden">
            <ProblemAlert error={claimQ.error} onRetry={() => void claimQ.refetch()} />
          </div>
        ) : null}
        {claim ? <EvidenceBody claim={claim} lang={lang} terms={contract.data?.terms} /> : null}
        {!claimQ.isPending && !claimQ.error && !claim ? (
          <div lang="en" dir="ltr">
            <EmptyState variant="bare" title={t('disputes.claim.notFound')} />
          </div>
        ) : null}
      </div>
    </PrintLayout>
  )
}

function DocumentFacts({ claim, lang }: { claim: ClaimDto; lang: PrintLanguage }) {
  const digits = claim.digits ?? 'LATIN'
  const date = claim.submittedOn ?? claim.createdOn
  return (
    <dl className="grid grid-cols-[auto_auto] gap-x-3 gap-y-0.5 text-start">
      <dt className="text-ink-3">
        {lang === 'ar' ? (
          <span lang="ar" className="font-arabic">
            {t('disputes.evidence.ar.number')}
          </span>
        ) : (
          t('disputes.evidence.number')
        )}
      </dt>
      <dd className="code-id" data-testid="evidence-claim-number">
        {claim.number}
      </dd>
      <dt className="text-ink-3">
        {lang === 'ar' ? (
          <span lang="ar" className="font-arabic">
            {t('disputes.evidence.ar.date')}
          </span>
        ) : (
          t('disputes.evidence.date')
        )}
      </dt>
      <dd>{lang === 'ar' ? <span lang="ar">{arabicDate(date, digits)}</span> : formatLocalDate(date)}</dd>
      {claim.periodStart && claim.periodEnd ? (
        <>
          <dt className="text-ink-3">
            {lang === 'ar' ? (
              <span lang="ar" className="font-arabic">
                {t('disputes.evidence.ar.period')}
              </span>
            ) : (
              t('disputes.evidence.period')
            )}
          </dt>
          <dd>
            {lang === 'ar' ? (
              <span lang="ar">
                {arabicDate(claim.periodStart, digits)} – {arabicDate(claim.periodEnd, digits)}
              </span>
            ) : (
              `${formatLocalDate(claim.periodStart, 'short')} – ${formatLocalDate(claim.periodEnd)}`
            )}
          </dd>
        </>
      ) : null}
    </dl>
  )
}

function EvidenceBody({ claim, lang, terms }: { claim: ClaimDto; lang: PrintLanguage; terms: Parameters<typeof liabilityRuleFor>[0] }) {
  const currency = claim.currency ?? 'EGP'
  const digits = claim.digits ?? 'LATIN'
  const lines = (claim.lines ?? []).filter((line) => !line.released)
  const claimable = claim.claimableMinor ?? lines.reduce((sum, line) => sum + (line.claimedMinor ?? 0), 0)
  const exposure = lines.reduce((sum, line) => sum + (line.exposureMinor ?? 0), 0)
  const providerEn = claim.providerNameEn ?? claim.providerCode ?? ''
  const providerAr = claim.providerNameAr ?? providerEn
  const amount = formatMoney(claimable, currency)
  const types = [...new Set(lines.map((line) => line.exceptionType).filter((type): type is NonNullable<typeof type> => Boolean(type)))]

  return (
    <>
      {claim.state === 'DRAFT' ? (
        <Passage
          lang={lang}
          className="rounded border border-caution-line bg-caution-subtle px-3 py-1.5 font-semibold text-caution"
          en={<p data-testid="evidence-draft">{t('disputes.evidence.draft')}</p>}
          ar={<p>{t('disputes.evidence.ar.draft')}</p>}
        />
      ) : null}

      <section className="space-y-1">
        <Passage
          lang={lang}
          en={
            <p>
              <span className="text-ink-3">{t('disputes.evidence.to')} </span>
              <strong>{providerEn}</strong>
              {claim.recipientEmail ? <span className="block text-ink-2">{claim.recipientEmail}</span> : null}
              {claim.providerReference ? (
                <span className="block text-ink-2">
                  {t('disputes.evidence.yourReference')} <CodeId value={claim.providerReference} />
                </span>
              ) : null}
            </p>
          }
          ar={
            <p>
              <span className="text-ink-3">{t('disputes.evidence.ar.to')} </span>
              <strong>{providerAr}</strong>
              {claim.providerReference ? (
                <span className="block text-ink-2">
                  {t('disputes.evidence.ar.yourReference')} <bdi className="code-id">{claim.providerReference}</bdi>
                </span>
              ) : null}
            </p>
          }
        />
      </section>

      <section>
        <Passage
          lang={lang}
          en={<p className="text-pretty">{t('disputes.evidence.statement', { provider: providerEn, amount, count: lines.length })}</p>}
          ar={<p className="text-pretty">{t('disputes.evidence.ar.statement', { provider: providerAr, amount, count: lines.length })}</p>}
        />
      </section>

      <section>
        <table className="w-full border-collapse text-[9.5pt]" data-testid="evidence-lines">
          <thead>
            <tr>
              <Heading lang={lang} en="#" ar="#" />
              <Heading lang={lang} en={t('disputes.evidence.col.awb')} ar={t('disputes.evidence.ar.col.awb')} />
              <Heading lang={lang} en={t('disputes.evidence.col.type')} ar={t('disputes.evidence.ar.col.type')} />
              <Heading lang={lang} en={t('disputes.evidence.col.eventDate')} ar={t('disputes.evidence.ar.col.eventDate')} />
              <Heading lang={lang} en={t('disputes.evidence.col.exposure')} ar={t('disputes.evidence.ar.col.exposure')} numeric />
              <Heading lang={lang} en={t('disputes.evidence.col.claimable')} ar={t('disputes.evidence.ar.col.claimable')} numeric />
            </tr>
          </thead>
          <tbody>
            {lines.map((line) => (
              <tr key={line.exceptionId ?? line.lineNo} className="break-inside-avoid border-b border-line align-top" data-testid={`evidence-line-${line.exceptionId}`}>
                <td className="px-1.5 py-1 tabular-nums">{line.lineNo}</td>
                <td className="px-1.5 py-1">
                  <bdi className="code-id">{line.awb}</bdi>
                  {line.evidenceKey ? <span className="block text-[8pt] break-all text-ink-3">{line.evidenceKey}</span> : null}
                </td>
                <td className="px-1.5 py-1">
                  <TypeCell lang={lang} line={line} />
                </td>
                <td className="px-1.5 py-1 whitespace-nowrap">{lang === 'ar' ? arabicDate(line.triggerDate, digits) : formatLocalDate(line.triggerDate)}</td>
                <td className="px-1.5 py-1 text-end">
                  <Money minor={line.exposureMinor ?? 0} currency={currency} showCurrency={false} />
                </td>
                <td className="px-1.5 py-1 text-end">
                  <Money minor={line.claimedMinor ?? 0} currency={currency} showCurrency={false} />
                  {line.capped ? (
                    <span className="block text-[8pt] text-ink-3">
                      {lang === 'ar' ? (
                        <span lang="ar" className="font-arabic">
                          {t('disputes.evidence.ar.capped', { cap: formatMoney(line.liabilityCapMinor ?? 0, currency) })}
                        </span>
                      ) : (
                        t('disputes.evidence.capped', { cap: formatMoney(line.liabilityCapMinor ?? 0, currency) })
                      )}
                    </span>
                  ) : null}
                </td>
              </tr>
            ))}
          </tbody>
          <tfoot>
            <tr className="border-t-2 border-line-strong font-semibold">
              <td className="px-1.5 py-1" colSpan={4}>
                {lang === 'ar' ? (
                  <span lang="ar" className="font-arabic">
                    {t('disputes.evidence.ar.total', { currency })}
                  </span>
                ) : (
                  t('disputes.evidence.total', { currency })
                )}
              </td>
              <td className="px-1.5 py-1 text-end">
                <Money minor={exposure} currency={currency} showCurrency={false} strong data-testid="evidence-total-exposure" />
              </td>
              <td className="px-1.5 py-1 text-end">
                <Money minor={claimable} currency={currency} showCurrency={false} strong data-testid="evidence-total-claimable" />
              </td>
            </tr>
          </tfoot>
        </table>
      </section>

      <section className="space-y-1.5" data-testid="evidence-terms">
        <Passage
          lang={lang}
          en={<h2 className="text-[11pt] font-semibold">{t('disputes.evidence.terms')}</h2>}
          ar={<h2 className="text-[11pt] font-semibold">{t('disputes.evidence.ar.terms')}</h2>}
        />
        {types.map((type) => {
          const rule = liabilityRuleFor(terms, type)
          const window = claimWindowFor(terms, type)
          const cap = rule?.capMinor !== undefined ? formatMoney(rule.capMinor, currency) : null
          return (
            <Passage
              key={type}
              lang={lang}
              en={
                <p>
                  <strong>{exceptionTypeLabel(type)}</strong>
                  {': '}
                  {rule ? liabilityRuleLabel(rule.rule) : t('disputes.claim.ruleUnknown')}
                  {cap ? `, ${t('disputes.evidence.capPerParcel', { cap })}` : ''}
                  {window !== undefined ? `; ${t('disputes.evidence.window', { days: window })}` : ''}
                </p>
              }
              ar={
                <p>
                  <strong>{exceptionTypeLabelAr(type)}</strong>
                  {': '}
                  {rule ? liabilityRuleLabelAr(rule.rule) : '—'}
                  {cap ? `، ${t('disputes.evidence.ar.capPerParcel', { cap })}` : ''}
                  {window !== undefined ? `؛ ${t('disputes.evidence.ar.window', { days: window })}` : ''}
                </p>
              }
            />
          )
        })}
        {terms?.responseTimeBd !== undefined ? (
          <Passage
            lang={lang}
            en={<p>{t('disputes.evidence.respond', { days: terms.responseTimeBd })}</p>}
            ar={<p>{t('disputes.evidence.ar.respond', { days: terms.responseTimeBd })}</p>}
          />
        ) : null}
      </section>

      <p className="text-[9pt] text-ink-3 print:hidden" lang="en" dir="ltr">
        {t('disputes.evidence.csvNote')}{' '}
        <a href={evidenceCsvPath(claim.id ?? '')} download className="underline underline-offset-2">
          {t('disputes.evidence.csv')}
        </a>
      </p>
    </>
  )
}
