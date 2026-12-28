import { ArrowLeft, Printer } from 'lucide-react'
import type { ReactNode } from 'react'
import { Link } from 'react-router'
import { Button } from '@/components/ui/button'
import { ToggleGroup, ToggleGroupItem } from '@/components/ui/toggle-group'
import { useDocumentTitle } from '@/hooks/use-document-title'
import { t } from '@/i18n'
import { cn } from '@/lib/utils'

export type PrintLanguage = 'en' | 'ar' | 'bilingual'

export type PrintLayoutProps = {
  /** en: English document. ar: Arabic document (the only place the kit sets dir="rtl"). bilingual: English layout with
   * Arabic passages next to the English ones (use <Bilingual>). */
  lang: PrintLanguage
  title: ReactNode
  /** Plain-text title for the browser tab and the PDF file name. */
  documentTitle: string
  /** Issuer block: entity name, registration, address. */
  issuer?: ReactNode
  /** Document facts on the opposite side: number, date, period. */
  meta?: ReactNode
  /** Where "Back" goes (the screen the print view came from). */
  backTo?: string
  /** Language switch or other controls, shown on screen only. */
  toolbar?: ReactNode
  children: ReactNode
  className?: string
}

/**
 * A printable document (evidence pack, statement of account, P&L): an A4 sheet on screen, clean paper in print.
 * The toolbar never prints. The footer always says the data is simulated, in the document language(s): demo documents
 * must never pass as real. English passages inside an Arabic document go in lang="en" dir="ltr" (or <Bilingual>).
 */
export function PrintLayout({ lang, title, documentTitle, issuer, meta, backTo, toolbar, children, className }: PrintLayoutProps) {
  useDocumentTitle(documentTitle)
  const rootLang = lang === 'ar' ? 'ar' : 'en'
  return (
    <div className="min-h-svh bg-canvas print:bg-white">
      <div className="sticky top-0 z-10 border-b border-line bg-surface/95 backdrop-blur-sm print:hidden" data-testid="print-toolbar">
        <div className="mx-auto flex max-w-[210mm] flex-wrap items-center justify-between gap-2 px-4 py-2">
          {backTo ? (
            <Button variant="ghost" size="sm" asChild>
              <Link to={backTo}>
                <ArrowLeft aria-hidden className="rtl:rotate-180" />
                {t('common.back')}
              </Link>
            </Button>
          ) : (
            <span />
          )}
          <div className="flex flex-wrap items-center gap-2">
            {toolbar}
            <Button size="sm" onClick={() => window.print()}>
              <Printer aria-hidden />
              {t('kit.print.print')}
            </Button>
          </div>
        </div>
      </div>
      <article
        lang={rootLang}
        dir={lang === 'ar' ? 'rtl' : 'ltr'}
        data-print-lang={lang}
        className={cn(
          'print-root mx-auto my-6 max-w-[210mm] border border-line bg-white px-[14mm] py-[12mm] text-[10.5pt] leading-normal text-ink shadow-xs print:my-0',
          lang === 'ar' && 'font-arabic',
          className,
        )}
      >
        <header className="mb-6 flex items-start justify-between gap-6 border-b border-line-strong pb-4">
          <div className="min-w-0 space-y-1">
            <h1 className="text-[15pt] leading-tight font-semibold">{title}</h1>
            {issuer ? <div className="text-[9.5pt] text-ink-2">{issuer}</div> : null}
          </div>
          {meta ? <div className="shrink-0 text-end text-[9.5pt] text-ink-2">{meta}</div> : null}
        </header>
        <div className="space-y-5">{children}</div>
        <footer className="mt-8 space-y-0.5 border-t border-line pt-2 text-[8.5pt] text-ink-3">
          {lang === 'ar' ? null : (
            <p lang="en" dir="ltr">
              {t('kit.print.footer')}
            </p>
          )}
          {lang === 'en' ? null : (
            <p lang="ar" dir="rtl" className="font-arabic">
              {t('kit.print.footerAr')}
            </p>
          )}
        </footer>
      </article>
    </div>
  )
}

/** English and Arabic side by side inside a bilingual document; the Arabic run gets lang="ar" and dir="auto". */
export function Bilingual({ en, ar, className }: { en: ReactNode; ar: ReactNode; className?: string }) {
  return (
    <div className={cn('grid grid-cols-2 gap-4', className)}>
      <div lang="en">{en}</div>
      <div lang="ar" dir="auto" className="font-arabic text-end">
        {ar}
      </div>
    </div>
  )
}

const PRINT_LANGUAGES: readonly PrintLanguage[] = ['en', 'ar', 'bilingual']

/** On-screen switch between the document languages (never printed). */
export function PrintLanguageSwitch({ value, onChange }: { value: PrintLanguage; onChange: (language: PrintLanguage) => void }) {
  return (
    <ToggleGroup
      type="single"
      variant="outline"
      size="sm"
      spacing={0}
      value={value}
      onValueChange={(next) => {
        if (next) onChange(next as PrintLanguage)
      }}
      aria-label={t('kit.print.language')}
    >
      {PRINT_LANGUAGES.map((language) => (
        <ToggleGroupItem key={language} value={language} className="px-2.5 text-xs">
          {t(`kit.print.lang.${language}`)}
        </ToggleGroupItem>
      ))}
    </ToggleGroup>
  )
}
