import { ArrowRight, FlaskConical, Info, Lock } from 'lucide-react'
import { Link, useSearchParams } from 'react-router'
import { KbdHint } from '@/components/kit/KbdHint'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { Brand } from '@/components/shell/Brand'
import { PersonaAvatar } from '@/components/shell/PersonaAvatar'
import { ScenarioPicker, useScenario } from '@/components/shell/ScenarioPicker'
import { Button } from '@/components/ui/button'
import { Skeleton } from '@/components/ui/skeleton'
import { Spinner } from '@/components/ui/spinner'
import { useMe, usePersonaLogin, usePersonas } from '@/features/auth/hooks'
import { type AppKind, appKindOf, groupPersonas, type Persona, personaAvailable, safeNextPath, tenantDisplayName, tenantKindLabel } from '@/features/auth/types'
import { useDocumentTitle } from '@/hooks/use-document-title'
import { useHotkeys } from '@/hooks/use-hotkeys'
import { t } from '@/i18n'
import { cn } from '@/lib/utils'

/**
 * The persona picker (screen 1, with the landing page): one click signs in to a private sandbox as one of the seven
 * back-office roles. Portal personas are listed but disabled until R2a. Keys 1 to 9 pick the available personas.
 */
export function LoginPage() {
  useDocumentTitle(t('auth.login.documentTitle'))
  const [params] = useSearchParams()
  const next = params.get('next')
  const scenario = useScenario()
  const personas = usePersonas()
  const me = useMe()
  const login = usePersonaLogin()

  const groups = groupPersonas(personas.data ?? [])
  const available = groups.flatMap((group) => group.personas).filter(personaAvailable)
  const pendingKey = login.isPending ? login.variables?.persona : undefined
  const signIn = (persona: Persona) => {
    if (!login.isPending && personaAvailable(persona)) login.mutate({ persona: persona.key, next, scenario })
  }
  const shortcutOf = (persona: Persona) => {
    const index = available.indexOf(persona)
    return index >= 0 && index < 9 ? String(index + 1) : undefined
  }

  useHotkeys(available.slice(0, 9).map((persona, index) => ({ keys: String(index + 1), handler: () => signIn(persona) })))

  const session = me.data
  return (
    <div className="min-h-svh bg-canvas" data-testid="login-page">
      <header className="border-b border-line bg-surface">
        <div className="mx-auto flex h-14 max-w-6xl items-center justify-between gap-4 px-6">
          <Link to="/" className="rounded-md outline-none focus-visible:ring-2 focus-visible:ring-ring/40" aria-label={t('shell.brand.home')}>
            <Brand caption={t('shell.brand.tagline')} />
          </Link>
          <span className="inline-flex items-center gap-1.5 rounded-md border border-line-strong px-2 py-1 text-xs font-medium text-ink-2">
            <FlaskConical aria-hidden className="size-3.5" />
            {t('shell.header.simulated')}
          </span>
        </div>
      </header>

      <div className="mx-auto grid max-w-6xl gap-10 px-6 py-10 lg:grid-cols-[minmax(0,21rem)_minmax(0,1fr)] lg:gap-14">
        <aside className="space-y-6">
          <div className="space-y-3">
            <p className="eyebrow">{t('auth.login.eyebrow')}</p>
            <h1 className="text-2xl leading-tight font-semibold tracking-tight text-balance text-ink">{t('auth.login.title')}</h1>
            <p className="text-sm text-pretty text-ink-2">{t('auth.login.intro', { tenant: t('auth.login.tenant') })}</p>
          </div>
          <ol className="space-y-2.5 border-s-2 border-line-strong ps-4 text-[13px] text-ink-2">
            <li>{t('auth.login.step1')}</li>
            <li>{t('auth.login.step2')}</li>
            <li>{t('auth.login.step3')}</li>
          </ol>
          {available.length > 0 ? (
            <p className="hidden items-center gap-1.5 text-xs text-ink-3 lg:flex">
              <KbdHint keys="1" />
              <span aria-hidden>–</span>
              <KbdHint keys={String(Math.min(9, available.length))} />
              {t('auth.login.hotkeys')}
            </p>
          ) : null}
          <Link to="/" className="inline-flex text-[13px] font-medium text-money underline-offset-4 hover:underline">
            {t('auth.login.aboutMizan')}
          </Link>
        </aside>

        <main className="min-w-0 space-y-6">
          {session ? (
            <div className="panel flex flex-wrap items-center justify-between gap-3 px-4 py-3" data-testid="login-current-session">
              <div className="flex min-w-0 items-center gap-3">
                <PersonaAvatar name={session.user.displayName} app={appKindOf(session.user.app)} />
                <div className="min-w-0 text-sm">
                  <p className="text-ink">{t('auth.login.signedInAs', { name: `${session.user.displayName} · ${session.user.title}` })}</p>
                  <p className="text-xs text-ink-3">
                    {t('auth.login.sessionDetail', { kind: tenantKindLabel(session.tenant.kind), tenant: tenantDisplayName(session.tenant.name) })}
                  </p>
                </div>
              </div>
              <Button asChild>
                <Link to={safeNextPath(next, session.user.app)}>
                  {t('auth.login.continue')}
                  <ArrowRight data-icon="inline-end" className="rtl:rotate-180" />
                </Link>
              </Button>
            </div>
          ) : next ? (
            <p className="flex items-center gap-2 text-[13px] text-ink-2">
              <Info className="size-4 text-ink-3" aria-hidden />
              {t('auth.login.next')}
            </p>
          ) : null}

          <ScenarioPicker mode="select" />

          {login.isError ? <ProblemAlert error={login.error} title={t('auth.login.failed')} /> : null}

          {personas.isPending ? (
            <PersonaGridSkeleton />
          ) : personas.isError ? (
            <ProblemAlert error={personas.error} title={t('auth.login.personasFailed')} onRetry={() => void personas.refetch()} />
          ) : (
            groups.map((group) => (
              <PersonaGroupSection
                key={group.app}
                app={group.app}
                personas={group.personas}
                shortcutOf={shortcutOf}
                pendingKey={pendingKey}
                currentKey={session?.user.persona}
                disabled={login.isPending}
                onPick={signIn}
              />
            ))
          )}
        </main>
      </div>
    </div>
  )
}

type PersonaGroupSectionProps = {
  app: AppKind
  personas: Persona[]
  shortcutOf: (persona: Persona) => string | undefined
  pendingKey: string | undefined
  currentKey: string | undefined
  disabled: boolean
  onPick: (persona: Persona) => void
}

function PersonaGroupSection({ app, personas, shortcutOf, pendingKey, currentKey, disabled, onPick }: PersonaGroupSectionProps) {
  const titleId = `persona-group-${app}-title`
  return (
    <section aria-labelledby={titleId} className="space-y-3">
      <div className="flex items-baseline justify-between gap-3 border-b border-line-strong pb-1.5">
        <h2 id={titleId} className="text-sm font-semibold text-ink">
          {app === 'portal' ? t('auth.login.group.portal') : t('auth.login.group.backoffice')}
        </h2>
        <p className="text-xs text-ink-3">{app === 'portal' ? t('auth.login.group.portalHint') : t('auth.login.group.backofficeHint')}</p>
      </div>
      <ul className="grid gap-3 sm:grid-cols-2 xl:grid-cols-3" data-testid={`persona-group-${app}`}>
        {personas.map((persona) => (
          <li key={persona.key}>
            <PersonaCard
              persona={persona}
              shortcut={shortcutOf(persona)}
              pending={pendingKey === persona.key}
              current={currentKey === persona.key}
              disabled={disabled}
              onPick={() => onPick(persona)}
            />
          </li>
        ))}
      </ul>
    </section>
  )
}

type PersonaCardProps = {
  persona: Persona
  shortcut: string | undefined
  pending: boolean
  current: boolean
  disabled: boolean
  onPick: () => void
}

function PersonaCard({ persona, shortcut, pending, current, disabled, onPick }: PersonaCardProps) {
  const app = appKindOf(persona.app)
  const usable = personaAvailable(persona)
  return (
    <button
      type="button"
      data-testid={`persona-${persona.key}`}
      data-available={usable}
      onClick={onPick}
      disabled={disabled || !usable}
      aria-busy={pending || undefined}
      aria-describedby={usable ? undefined : `persona-${persona.key}-later`}
      className={cn(
        'group panel relative flex h-full w-full flex-col gap-3 p-4 text-start transition-[border-color,background-color] outline-none',
        'focus-visible:border-money focus-visible:ring-2 focus-visible:ring-ring/30',
        usable && 'hover:border-ink-3 hover:bg-hover/40',
        usable && disabled && !pending && 'opacity-60',
        !usable && 'cursor-not-allowed border-dashed bg-subtle/60',
        current && 'border-money',
      )}
    >
      <span className="flex items-start gap-3">
        <PersonaAvatar name={persona.displayName} app={app} size="lg" />
        <span className="min-w-0 flex-1">
          <span className={cn('block truncate font-semibold', usable ? 'text-ink' : 'text-ink-2')}>{persona.displayName}</span>
          <span className="block truncate text-[13px] text-ink-3">{persona.title}</span>
        </span>
        {pending ? <Spinner className="size-4 text-money" /> : shortcut ? <KbdHint keys={shortcut} className="opacity-70 group-hover:opacity-100" /> : null}
      </span>
      <span dir="auto" className="line-clamp-3 text-[13px] leading-relaxed text-ink-2">
        {persona.description}
      </span>
      {!usable || current ? (
        <span className="mt-auto flex items-center justify-between gap-2 text-xs">
          {usable ? null : (
            <span id={`persona-${persona.key}-later`} className="inline-flex items-center gap-1 font-medium text-ink-2">
              <Lock aria-hidden className="size-3.5" />
              {t('auth.login.portalLater')}
            </span>
          )}
          {current ? <span className="font-medium text-money">{t('auth.login.current')}</span> : null}
        </span>
      ) : null}
    </button>
  )
}

function PersonaGridSkeleton() {
  return (
    <div className="grid gap-3 sm:grid-cols-2 xl:grid-cols-3" aria-hidden>
      {Array.from({ length: 6 }, (_, index) => (
        <div key={index} className="panel space-y-3 p-4">
          <div className="flex items-center gap-3">
            <Skeleton className="size-10 rounded-full bg-subtle" />
            <div className="flex-1 space-y-2">
              <Skeleton className="h-3 w-2/3 bg-subtle" />
              <Skeleton className="h-3 w-1/2 bg-subtle" />
            </div>
          </div>
          <Skeleton className="h-3 w-full bg-subtle" />
          <Skeleton className="h-3 w-4/5 bg-subtle" />
        </div>
      ))}
    </div>
  )
}
