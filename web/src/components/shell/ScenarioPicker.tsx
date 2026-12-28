import { CalendarCheck, Rocket } from 'lucide-react'
import { Link, useSearchParams } from 'react-router'
import { type MessageKey, t } from '@/i18n'
import { cn } from '@/lib/utils'

/**
 * Demo scenarios (r2b 9.1, r2-integration 6.4): each is a SEED tenant the demo login clones. `going-live` is the
 * default (R1, R2a, R2c tours); `month-end` is the R2b close tour.
 */
export const SCENARIOS = ['going-live', 'month-end'] as const
export type Scenario = (typeof SCENARIOS)[number]
export const DEFAULT_SCENARIO: Scenario = 'going-live'

const LABELS: Record<Scenario, { title: MessageKey; detail: MessageKey; icon: typeof Rocket }> = {
  'going-live': { title: 'shell.scenario.going-live', detail: 'shell.scenario.going-live.detail', icon: Rocket },
  'month-end': { title: 'shell.scenario.month-end', detail: 'shell.scenario.month-end.detail', icon: CalendarCheck },
}

export function parseScenario(value: string | null | undefined): Scenario {
  return SCENARIOS.find((scenario) => scenario === value) ?? DEFAULT_SCENARIO
}

/** The scenario of the current URL (`?scenario=`), default `going-live`. */
export function useScenario(): Scenario {
  const [params] = useSearchParams()
  return parseScenario(params.get('scenario'))
}

/**
 * Scenario picker (`landing-scenario-<scenario>`). `mode="link"` (landing page): each option opens the persona picker
 * at `/login?scenario=`; `mode="select"` (persona picker): each option sets `?scenario=` in place.
 */
export function ScenarioPicker({ mode, onDark = false, className }: { mode: 'link' | 'select'; onDark?: boolean; className?: string }) {
  const [params, setParams] = useSearchParams()
  const current = parseScenario(params.get('scenario'))
  return (
    <fieldset className={cn('space-y-2', className)} data-testid="scenario-picker">
      <legend className={cn('mb-2 text-[13px] font-medium', onDark ? 'text-forest-ink' : 'text-ink-2')}>{t('shell.scenario.label')}</legend>
      <div className="grid gap-2 sm:grid-cols-2">
        {SCENARIOS.map((scenario) => {
          const { title, detail, icon: Icon } = LABELS[scenario]
          const selected = mode === 'select' && scenario === current
          const body = (
            <>
              <Icon aria-hidden className={cn('mt-0.5 size-4 shrink-0', onDark ? 'text-brass' : selected ? 'text-money' : 'text-ink-3')} />
              <span className="min-w-0">
                <span className={cn('block text-sm font-semibold', onDark ? 'text-white' : 'text-ink')}>{t(title)}</span>
                <span className={cn('block text-xs', onDark ? 'text-forest-ink' : 'text-ink-3')}>{t(detail)}</span>
              </span>
            </>
          )
          const classes = cn(
            'flex items-start gap-2.5 rounded-xl border px-3.5 py-3 text-start outline-none focus-visible:ring-2',
            onDark ? 'bg-forest-2 hover:border-brass focus-visible:ring-brass' : 'bg-surface hover:bg-hover focus-visible:ring-ring/40',
            onDark ? 'border-forest-line' : selected ? 'border-money ring-1 ring-money' : 'border-line',
          )
          return mode === 'link' ? (
            <Link key={scenario} to={`/login?scenario=${scenario}`} className={classes} data-testid={`landing-scenario-${scenario}`}>
              {body}
            </Link>
          ) : (
            <button
              key={scenario}
              type="button"
              aria-pressed={selected}
              className={classes}
              data-testid={`landing-scenario-${scenario}`}
              onClick={() => {
                const next = new URLSearchParams(params)
                next.set('scenario', scenario)
                setParams(next, { replace: true })
              }}
            >
              {body}
            </button>
          )
        })}
      </div>
    </fieldset>
  )
}
