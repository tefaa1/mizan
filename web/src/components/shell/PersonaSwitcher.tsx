import { Check, ChevronsUpDown, Lock } from 'lucide-react'
import { PersonaAvatar } from '@/components/shell/PersonaAvatar'
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuGroup,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from '@/components/ui/dropdown-menu'
import { Spinner } from '@/components/ui/spinner'
import { useSwitchPersona } from '@/features/auth/hooks'
import { useSession } from '@/features/auth/session'
import { appKindOf, groupPersonas, personaAvailable } from '@/features/auth/types'
import { t } from '@/i18n'

/**
 * Header persona switcher: the same sandbox seen by another role. The trigger names the current persona
 * (`data-persona` for tests). Portal personas (R2a) open /portal in the same sandbox; a persona the API marks unavailable is listed but disabled.
 */
export function PersonaSwitcher() {
  const { me } = useSession()
  const { switchTo, isPending, pendingKey } = useSwitchPersona()
  const groups = groupPersonas(me.personas)

  return (
    <DropdownMenu>
      <DropdownMenuTrigger
        data-testid="current-persona"
        data-persona={me.user.persona}
        title={t('shell.persona.trigger', { name: me.user.displayName, title: me.user.title })}
        className="inline-flex h-8 max-w-56 min-w-0 items-center gap-2 rounded-md px-1.5 text-start outline-none hover:bg-hover focus-visible:ring-2 focus-visible:ring-ring/40 aria-expanded:bg-hover"
      >
        <span className="sr-only">{t('shell.persona.title')}: </span>
        {isPending ? <Spinner className="size-6 p-1" /> : <PersonaAvatar name={me.user.displayName} size="sm" />}
        <span className="flex min-w-0 flex-col leading-tight max-md:hidden">
          <span className="truncate text-[13px] font-medium text-ink">{me.user.displayName}</span>
          <span className="truncate text-[11px] text-ink-3">{me.user.title}</span>
        </span>
        <ChevronsUpDown aria-hidden className="size-3.5 shrink-0 text-ink-3" />
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end" className="w-80" data-testid="persona-menu">
        <DropdownMenuLabel className="space-y-0.5 py-2">
          <span className="block text-[13px] font-semibold text-ink">{t('shell.persona.title')}</span>
          <span className="block text-xs font-normal text-ink-3">{t('shell.persona.subtitle')}</span>
        </DropdownMenuLabel>
        {groups.map((group) => (
          <DropdownMenuGroup key={group.app}>
            <DropdownMenuSeparator />
            <DropdownMenuLabel className="eyebrow py-1">
              {group.app === 'portal' ? t('shell.persona.group.portal') : t('shell.persona.group.backoffice')}
            </DropdownMenuLabel>
            {group.personas.map((persona) => {
              const current = persona.key === me.user.persona
              const usable = personaAvailable(persona)
              return (
                <DropdownMenuItem
                  key={persona.key}
                  data-testid={`switch-persona-${persona.key}`}
                  disabled={!usable || isPending}
                  aria-current={current || undefined}
                  onSelect={() => {
                    if (!current) switchTo(persona.key)
                  }}
                  className="gap-2.5 py-1.5"
                >
                  <PersonaAvatar name={persona.displayName} app={appKindOf(persona.app)} size="sm" />
                  <span className="flex min-w-0 flex-1 flex-col leading-tight">
                    <span className="truncate text-[13px] text-ink">{persona.displayName}</span>
                    <span className="truncate text-[11px] text-ink-3">{usable ? persona.title : t('shell.persona.unavailable')}</span>
                  </span>
                  {pendingKey === persona.key ? (
                    <Spinner className="size-3.5" />
                  ) : current ? (
                    <Check aria-label={t('shell.persona.current')} className="size-4 text-money" />
                  ) : !usable ? (
                    <Lock aria-hidden className="size-3.5 text-ink-3" />
                  ) : null}
                </DropdownMenuItem>
              )
            })}
          </DropdownMenuGroup>
        ))}
      </DropdownMenuContent>
    </DropdownMenu>
  )
}
