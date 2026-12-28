import { useLayoutEffect, useRef } from 'react'

/**
 * Dialogs opened from code (a row's Enter, a header button wired through state, a hotkey) have no Radix Trigger, so
 * Radix would drop focus on <body> when they close. This remembers what had focus when `open` turned true and puts
 * focus back there on close, if that element is still in the document. Pass the result as `onCloseAutoFocus`.
 */
export function useReturnFocus(open: boolean): (event: Event) => void {
  const returnTo = useRef<HTMLElement | null>(null)
  // A layout effect runs before Radix's focus scope (a passive effect) moves focus into the dialog.
  useLayoutEffect(() => {
    if (!open) return
    const active = document.activeElement
    returnTo.current = active instanceof HTMLElement && active !== document.body ? active : null
  }, [open])
  return (event: Event) => {
    const target = returnTo.current
    returnTo.current = null
    if (!target?.isConnected) return
    event.preventDefault()
    target.focus({ preventScroll: true })
  }
}
