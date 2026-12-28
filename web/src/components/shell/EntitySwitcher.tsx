import { useQueryClient } from '@tanstack/react-query'
import { Building2, Check, ChevronsUpDown } from 'lucide-react'
import { useState } from 'react'
import { selectEntity, sessionEntities, syncEntitySelection, useCurrentEntity } from '@/app/entity'
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from '@/components/ui/dropdown-menu'
import { useSession } from '@/features/auth/session'
import { t } from '@/i18n'

/**
 * Applies the tab's stored entity choice before the shell's queries run (r2c G9). Rendered once at the top of a
 * shell: it sets the API client's default `X-Mizan-Entity` synchronously during render, for the current session.
 */
export function useEntitySelection(): string | null {
  const { me } = useSession()
  return syncEntitySelection(me.tenant.id, sessionEntities(me))
}

/**
 * Header entity switcher (r2c G9, `data-testid="shell-entity-switcher"`): shown only when the session sees more than
 * one legal entity. Picking one sends it as `X-Mizan-Entity` on every call of this tab, keeps it in sessionStorage and
 * refetches every query; the trigger shows the entity code and its functional currency.
 */
export function EntitySwitcher() {
  const { me } = useSession()
  const queryClient = useQueryClient()
  const current = useCurrentEntity()
  const entities = sessionEntities(me)
  const [selected, setSelected] = useState<string | null>(() => syncEntitySelection(me.tenant.id, entities))
  if (entities.length < 2) return null

  const activeId = selected ?? current.data?.id ?? entities[0]?.id
  const active = entities.find((entity) => entity.id === activeId) ?? entities[0]
  const choose = (id: string) => {
    if (id === activeId) return
    setSelected(id)
    selectEntity(queryClient, me.tenant.id, id)
  }

  return (
    <DropdownMenu>
      <DropdownMenuTrigger
        data-testid="shell-entity-switcher"
        data-entity={active?.code}
        className="inline-flex h-6 shrink-0 items-center gap-1.5 rounded-sm border border-line bg-surface px-1.5 text-[11px] font-medium text-ink outline-none hover:bg-hover focus-visible:ring-2 focus-visible:ring-ring/40"
      >
        <Building2 aria-hidden className="size-3.5 text-ink-3" />
        <span className="font-mono">{active?.code}</span>
        {active?.functionalCurrency ? (
          <span className="text-ink-3" data-testid="shell-entity-currency">
            {active.functionalCurrency}
          </span>
        ) : null}
        <span className="sr-only">{t('shell.entity.switch')}</span>
        <ChevronsUpDown aria-hidden className="size-3 text-ink-3" />
      </DropdownMenuTrigger>
      <DropdownMenuContent align="start" className="w-72">
        <DropdownMenuLabel className="space-y-0.5 py-2">
          <span className="block text-[13px] font-semibold text-ink">{t('shell.entity.title')}</span>
          <span className="block text-xs font-normal text-ink-3">{t('shell.entity.subtitle')}</span>
        </DropdownMenuLabel>
        <DropdownMenuSeparator />
        {entities.map((entity) => {
          const isActive = entity.id === active?.id
          return (
            <DropdownMenuItem
              key={entity.id}
              data-testid={`shell-entity-option-${entity.code}`}
              aria-current={isActive || undefined}
              onSelect={() => choose(entity.id as string)}
              className="gap-2.5 py-1.5"
            >
              <span className="w-12 shrink-0 font-mono text-xs text-ink-2">{entity.code}</span>
              <span className="flex min-w-0 flex-1 flex-col leading-tight">
                <span className="truncate text-[13px] text-ink">{entity.nameEn}</span>
                <span className="truncate text-[11px] text-ink-3">{entity.functionalCurrency}</span>
              </span>
              {isActive ? <Check aria-label={t('shell.entity.current')} className="size-4 text-money" /> : null}
            </DropdownMenuItem>
          )
        })}
      </DropdownMenuContent>
    </DropdownMenu>
  )
}
