import { ArrowRight, Ban, Building2, FileSpreadsheet, FlaskConical, Landmark, type LucideIcon, Plug, Scale, SearchX } from 'lucide-react'
import { Link } from 'react-router'
import { Waterfall, type WaterfallStep } from '@/components/kit/Waterfall'
import { Brand } from '@/components/shell/Brand'
import { ScenarioPicker } from '@/components/shell/ScenarioPicker'
import { Button } from '@/components/ui/button'
import { useDocumentTitle } from '@/hooks/use-document-title'
import { AiModeBadge } from '@/features/ai/public'
import { type MessageKey, t } from '@/i18n'

/** Swift Courier, November 2026 (fictional, simulated): the bands add up to the collected total, to the piastre. */
const COLLECTED_MINOR = 128_435_000
const FIGURE_STEPS: WaterfallStep[] = [
  { kind: 'band', key: 'fees', label: t('landing.figure.fees'), amountMinor: 5_894_000, tone: 'neutral' },
  { kind: 'subtotal', key: 'remitted', label: t('landing.figure.remitted') },
  { kind: 'band', key: 'banked', label: t('landing.figure.banked'), amountMinor: 120_213_000, tone: 'money' },
  { kind: 'band', key: 'unexplained', label: t('landing.figure.unexplained'), amountMinor: 2_328_000, tone: 'negative' },
]

const HONEST_LABELS: { icon: LucideIcon; label: MessageKey }[] = [
  { icon: FlaskConical, label: 'landing.honest.simulated' },
  { icon: Building2, label: 'landing.honest.fictional' },
  { icon: Plug, label: 'landing.honest.mock' },
  { icon: Ban, label: 'landing.honest.noMoney' },
]

const PROBLEMS: { icon: LucideIcon; title: MessageKey; body: MessageKey }[] = [
  { icon: FileSpreadsheet, title: 'landing.problems.statements.title', body: 'landing.problems.statements.body' },
  { icon: Landmark, title: 'landing.problems.bank.title', body: 'landing.problems.bank.body' },
  { icon: SearchX, title: 'landing.problems.leaks.title', body: 'landing.problems.leaks.body' },
  { icon: Scale, title: 'landing.problems.books.title', body: 'landing.problems.books.body' },
]

const STORY: MessageKey[] = ['landing.story.1', 'landing.story.2', 'landing.story.3', 'landing.story.4', 'landing.story.5']

/** The public front door at /: what Mizan is, for whom, and one click into the demo. No images, no tracking. */
export function LandingPage() {
  useDocumentTitle(t('landing.documentTitle'))
  return (
    <div className="flex min-h-svh flex-col bg-canvas text-ink" data-testid="landing-page">
      <header className="bg-forest text-white">
        <div className="mx-auto flex h-18 max-w-6xl items-center justify-between gap-6 px-6">
          <Brand onDark caption={t('shell.brand.tagline')} />
          <nav aria-label={t('landing.nav.label')} className="flex items-center gap-1 text-[13px]">
            <a href="#how" className="hidden rounded-md px-3 py-1.5 text-forest-ink hover:bg-forest-2 hover:text-white sm:inline-flex">
              {t('landing.nav.how')}
            </a>
            <a href="#honest" className="hidden rounded-md px-3 py-1.5 text-forest-ink hover:bg-forest-2 hover:text-white sm:inline-flex">
              {t('landing.nav.honest')}
            </a>
            <AiModeBadge className="ms-2 hidden border-forest-line text-forest-ink sm:inline-flex" />
            <Button variant="outline" size="sm" asChild className="ms-2 border-forest-line bg-transparent text-white hover:bg-forest-2 hover:text-white">
              <Link to="/login">{t('landing.nav.signIn')}</Link>
            </Button>
          </nav>
        </div>
      </header>

      <main className="flex-1">
        <section className="bg-forest text-white">
          <div className="mx-auto grid max-w-6xl items-center gap-12 px-6 pt-10 pb-20 lg:grid-cols-[minmax(0,1fr)_minmax(0,1.05fr)] lg:pt-16 lg:pb-24">
            <div>
              <h1>
                <span className="block text-xl font-medium text-brass">{t('landing.hero.title')}</span>
                <span className="mt-3 block text-5xl leading-[1.05] font-semibold tracking-tight text-balance sm:text-6xl">{t('landing.hero.tagline')}</span>
              </h1>
              <p className="mt-6 max-w-xl text-base leading-relaxed text-pretty text-forest-ink">{t('landing.hero.lead')}</p>
              <div className="mt-8 flex flex-wrap items-center gap-3">
                <Button size="lg" asChild data-testid="landing-open-demo" className="h-12 bg-brass px-6 text-base font-semibold text-forest hover:bg-white focus-visible:ring-brass">
                  <Link to="/login">
                    {t('landing.hero.cta')}
                    <ArrowRight data-icon="inline-end" className="rtl:rotate-180" />
                  </Link>
                </Button>
                <Button size="lg" variant="ghost" asChild className="h-12 px-4 text-base hover:bg-forest-2 hover:text-white">
                  <a href="#how">{t('landing.hero.secondary')}</a>
                </Button>
              </div>
              <p className="mt-3 text-[13px] text-forest-ink">{t('landing.hero.ctaHint')}</p>
              <ScenarioPicker mode="link" onDark className="mt-8 max-w-xl" />
            </div>
            <div className="space-y-2">
              <Waterfall
                title={t('landing.figure.title')}
                currency="EGP"
                total={{ key: 'collected', label: t('landing.figure.collected'), amountMinor: COLLECTED_MINOR }}
                steps={FIGURE_STEPS}
                data-testid="landing-waterfall"
                height={260}
                className="border-0 p-6 text-ink sm:p-8"
              />
              <p className="px-1 pt-1 text-xs text-forest-ink">{t('landing.figure.caption')}</p>
            </div>
          </div>
        </section>

        <section id="honest" aria-label={t('landing.honest.label')} className="scroll-mt-4 border-b border-line">
          <ul className="mx-auto grid max-w-6xl grid-cols-2 gap-px px-6 py-0 lg:grid-cols-4">
            {HONEST_LABELS.map(({ icon: Icon, label }) => (
              <li key={label} className="flex items-center gap-2.5 py-4 text-[13px] font-medium text-ink-2">
                <Icon aria-hidden className="size-4 shrink-0 text-ink-3" />
                {t(label)}
              </li>
            ))}
          </ul>
        </section>

        <section id="how" aria-labelledby="landing-problems" className="mx-auto max-w-6xl scroll-mt-4 px-6 py-16">
          <h2 id="landing-problems" className="max-w-2xl text-4xl font-semibold tracking-tight text-balance">
            {t('landing.problems.title')}
          </h2>
          <ol className="mt-10 grid gap-x-12 gap-y-10 sm:grid-cols-2">
            {PROBLEMS.map(({ icon: Icon, title, body }) => (
              <li key={title} className="grid grid-cols-[auto_minmax(0,1fr)] gap-x-5 gap-y-1.5">
                <span aria-hidden className="row-span-2 grid size-12 place-items-center rounded-2xl bg-forest text-brass">
                  <Icon className="size-5" />
                </span>
                <h3 className="text-lg font-semibold">{t(title)}</h3>
                <p className="text-[15px] leading-relaxed text-pretty text-ink-2">{t(body)}</p>
              </li>
            ))}
          </ol>
        </section>

        <section aria-labelledby="landing-story" className="border-y border-line bg-surface">
          <div className="mx-auto grid max-w-6xl gap-10 px-6 py-16 lg:grid-cols-[minmax(0,20rem)_minmax(0,1fr)]">
            <div className="space-y-3">
              <h2 id="landing-story" className="text-4xl font-semibold tracking-tight">
                {t('landing.story.title')}
              </h2>
              <p className="text-sm leading-relaxed text-ink-2">{t('landing.story.intro')}</p>
            </div>
            <ol className="relative space-y-5 border-s border-line-strong ps-6">
              {STORY.map((step, index) => (
                <li key={step} className="relative text-[15px] leading-relaxed text-ink">
                  <span
                    aria-hidden
                    className="absolute -start-[2.15rem] top-0.5 grid size-5 place-items-center rounded-full border border-line-strong bg-surface font-mono text-[10px] text-ink-2"
                  >
                    {index + 1}
                  </span>
                  {t(step)}
                </li>
              ))}
            </ol>
          </div>
        </section>

        <section className="mx-auto grid max-w-6xl gap-10 px-6 py-16 md:grid-cols-2">
          <div className="space-y-2">
            <h2 className="text-xl font-semibold tracking-tight">{t('landing.who.title')}</h2>
            <p className="text-[15px] leading-relaxed text-pretty text-ink">{t('landing.who.body')}</p>
          </div>
          <div className="space-y-2">
            <h2 className="text-xl font-semibold tracking-tight">{t('landing.what.title')}</h2>
            <p className="text-[15px] leading-relaxed text-pretty text-ink">{t('landing.what.body')}</p>
          </div>
          <div className="md:col-span-2">
            <Button size="lg" asChild>
              <Link to="/login">
                {t('landing.hero.cta')}
                <ArrowRight data-icon="inline-end" className="rtl:rotate-180" />
              </Link>
            </Button>
          </div>
        </section>
      </main>

      <footer className="border-t border-line bg-surface">
        <div className="mx-auto flex max-w-6xl flex-wrap items-center justify-between gap-4 px-6 py-6 text-xs text-ink-3">
          <p className="max-w-2xl">{t('landing.footer.note')}</p>
          <p lang="ar" className="font-arabic text-sm text-ink-2">
            ميزان
          </p>
        </div>
      </footer>
    </div>
  )
}
