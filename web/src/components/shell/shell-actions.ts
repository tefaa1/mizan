import { createContext, useContext } from 'react'

/** Shell-level dialogs that several places can open (header, command palette, keyboard shortcuts). */
export type ShellActions = {
  openCommandPalette: () => void
  openResetDemo: () => void
  openAdvanceClock: () => void
  openShortcuts: () => void
}

export const ShellActionsContext = createContext<ShellActions | null>(null)

export function useShellActions(): ShellActions {
  const actions = useContext(ShellActionsContext)
  if (!actions) throw new Error('useShellActions() must be used inside the app shell')
  return actions
}
