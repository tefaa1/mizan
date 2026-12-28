import { useMemo, useState } from 'react'
import { Outlet, useNavigate } from 'react-router'
import { NAV_ENTRIES } from '@/app/features'
import { SECTION_LABELS, visibleEntries } from '@/app/nav'
import { CommandPalette, type PaletteItem } from '@/components/kit/CommandPalette'
import { AppHeader } from '@/components/shell/AppHeader'
import { AppSidebar } from '@/components/shell/AppSidebar'
import { AdvanceClockDialog, ResetDemoDialog } from '@/components/shell/DemoControls'
import { useEntitySelection } from '@/components/shell/EntitySwitcher'
import { StepUpHost } from '@/components/kit/StepUpDialog'
import { type ShellActions, ShellActionsContext } from '@/components/shell/shell-actions'
import { ShortcutsDialog } from '@/components/shell/ShortcutsDialog'
import { SidebarInset, SidebarProvider } from '@/components/ui/sidebar'
import { useAiInstalled } from '@/features/ai/public'
import { useSession } from '@/features/auth/session'
import { useHotkeys } from '@/hooks/use-hotkeys'
import { t } from '@/i18n'
import { readCookie } from '@/lib/api'

type ShellDialog = 'palette' | 'reset' | 'advance' | 'shortcuts' | null

/** shadcn's sidebar remembers its state in this cookie (set by SidebarProvider). */
const SIDEBAR_COOKIE = 'sidebar_state'

/**
 * Back-office shell (/app/*): grouped sidebar from the features' nav entries, sticky header with the business
 * context, the command palette (mod+K, navigation only), "g x" go-to shortcuts and the demo dialogs.
 */
export function AppShell() {
  const navigate = useNavigate()
  const { can } = useSession()
  // Before any page query runs: this tab's entity choice (r2c G9) goes out as X-Mizan-Entity.
  useEntitySelection()
  const [dialog, setDialog] = useState<ShellDialog>(null)
  const [sidebarOpen] = useState(() => readCookie(SIDEBAR_COOKIE) !== 'false')

  const actions = useMemo<ShellActions>(
    () => ({
      openCommandPalette: () => setDialog('palette'),
      openResetDemo: () => setDialog('reset'),
      openAdvanceClock: () => setDialog('advance'),
      openShortcuts: () => setDialog('shortcuts'),
    }),
    [],
  )
  const dialogProps = (name: Exclude<ShellDialog, null>) => ({
    open: dialog === name,
    onOpenChange: (open: boolean) => setDialog(open ? name : null),
  })

  const aiInstalled = useAiInstalled()
  const entries = visibleEntries(NAV_ENTRIES, can).filter((entry) => aiInstalled || !entry.aiOnly)
  const paletteItems: PaletteItem[] = entries.map((entry) => ({
    id: entry.id,
    label: t(entry.label),
    group: t(SECTION_LABELS[entry.section]),
    icon: entry.icon,
    shortcut: entry.shortcut,
    keywords: entry.keywords,
  }))
  useHotkeys([
    { keys: 'mod+k', handler: () => setDialog((current) => (current === 'palette' ? null : 'palette')), allowInInputs: true },
    { keys: '?', handler: () => setDialog('shortcuts'), enabled: dialog === null },
    ...entries
      .filter((entry) => entry.shortcut)
      .map((entry) => ({ keys: entry.shortcut as string, handler: () => void navigate(entry.to), enabled: dialog === null })),
  ])

  return (
    <ShellActionsContext value={actions}>
      <SidebarProvider defaultOpen={sidebarOpen} data-testid="app-shell" className="bg-canvas">
        <a
          href="#main-content"
          className="sr-only focus:not-sr-only focus:fixed focus:start-3 focus:top-2 focus:z-50 focus:rounded-md focus:bg-money focus:px-3 focus:py-1.5 focus:text-sm focus:text-white"
        >
          {t('shell.skip')}
        </a>
        <AppSidebar />
        <SidebarInset className="min-w-0 bg-canvas">
          <AppHeader />
          <div id="main-content" tabIndex={-1} className="mx-auto w-full max-w-[100rem] flex-1 px-4 pt-7 pb-16 outline-none md:px-8">
            <Outlet />
          </div>
        </SidebarInset>
        <CommandPalette
          {...dialogProps('palette')}
          items={paletteItems}
          onSelect={(item) => {
            const entry = entries.find((candidate) => candidate.id === item.id)
            setDialog(null)
            if (entry) void navigate(entry.to)
          }}
        />
        <ShortcutsDialog {...dialogProps('shortcuts')} entries={entries} />
        {can('demo:reset') ? <ResetDemoDialog {...dialogProps('reset')} /> : null}
        {can('demo:clock') ? <AdvanceClockDialog {...dialogProps('advance')} /> : null}
        <StepUpHost />
      </SidebarProvider>
    </ShellActionsContext>
  )
}
