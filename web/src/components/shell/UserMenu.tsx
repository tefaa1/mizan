import { BookOpen, Component, EllipsisVertical, Keyboard, LogOut, Stethoscope } from 'lucide-react'
import { Link } from 'react-router'
import { KbdHint } from '@/components/kit/KbdHint'
import { useShellActions } from '@/components/shell/shell-actions'
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuGroup,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from '@/components/ui/dropdown-menu'
import { useLogout } from '@/features/auth/hooks'
import { useSession } from '@/features/auth/session'
import { tenantDisplayName, tenantKindLabel } from '@/features/auth/types'
import { t } from '@/i18n'

/** Account menu (the kebab beside the persona): who is signed in, keyboard help, developer links and sign out. */
export function UserMenu() {
  const { me } = useSession()
  const { openShortcuts } = useShellActions()
  const logout = useLogout()
  return (
    <DropdownMenu>
      <DropdownMenuTrigger
        data-testid="user-menu"
        aria-label={t('shell.user.menu')}
        className="grid size-8 place-items-center rounded-md text-ink-2 outline-none hover:bg-hover hover:text-ink focus-visible:ring-2 focus-visible:ring-ring/40 aria-expanded:bg-hover"
      >
        <EllipsisVertical aria-hidden className="size-4" />
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end" className="w-64">
        <DropdownMenuLabel className="space-y-0.5 py-2">
          <span className="block truncate text-[13px] font-semibold text-ink">{me.user.displayName}</span>
          <span className="block truncate text-xs font-normal text-ink-3">{me.user.title}</span>
          <span className="block truncate text-xs font-normal text-ink-3">
            {t('shell.header.sandboxOf', { kind: tenantKindLabel(me.tenant.kind), tenant: tenantDisplayName(me.tenant.name) })}
          </span>
        </DropdownMenuLabel>
        <DropdownMenuSeparator />
        <DropdownMenuItem onSelect={openShortcuts}>
          <Keyboard aria-hidden />
          {t('shell.user.shortcuts')}
          <KbdHint keys="?" className="ms-auto" />
        </DropdownMenuItem>
        <DropdownMenuSeparator />
        <DropdownMenuGroup>
          <DropdownMenuLabel className="eyebrow py-1">{t('shell.user.developers')}</DropdownMenuLabel>
          <DropdownMenuItem asChild>
            <Link to="/app/kit" data-testid="open-kit">
              <Component aria-hidden />
              {t('shell.user.kit')}
            </Link>
          </DropdownMenuItem>
          <DropdownMenuItem asChild>
            <a href="/api/docs" target="_blank" rel="noreferrer">
              <BookOpen aria-hidden />
              {t('shell.user.api')}
            </a>
          </DropdownMenuItem>
          <DropdownMenuItem asChild>
            <Link to="/dev/skeleton">
              <Stethoscope aria-hidden />
              {t('shell.user.diagnostics')}
            </Link>
          </DropdownMenuItem>
        </DropdownMenuGroup>
        <DropdownMenuSeparator />
        <DropdownMenuItem data-testid="logout" disabled={logout.isPending} onSelect={() => logout.mutate()}>
          <LogOut aria-hidden />
          {t('shell.user.signOut')}
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  )
}
