import { useEffect, useRef } from 'react'

export const IS_MAC = typeof navigator !== 'undefined' && /mac|iphone|ipad|ipod/i.test(navigator.userAgent)

/**
 * Key binding grammar:
 * - combos: "mod+k" (Cmd on macOS, Ctrl elsewhere), "shift+/", "escape"
 * - two-key sequences: "g a" (press g, then a within 1.2 s), used for "go to" navigation
 */
export type HotkeyBinding = {
  keys: string
  handler: (event: KeyboardEvent) => void
  enabled?: boolean
  /** Fire even while typing in an input (default: only combos with mod fire there). */
  allowInInputs?: boolean
}

const SEQUENCE_WINDOW_MS = 1200

function isEditable(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false
  if (target.isContentEditable) return true
  const tag = target.tagName
  return tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT'
}

type Combo = { key: string; mod: boolean; shift: boolean; alt: boolean }

function parseCombo(spec: string): Combo {
  const parts = spec.toLowerCase().split('+')
  const key = parts[parts.length - 1]
  return { key, mod: parts.includes('mod'), shift: parts.includes('shift'), alt: parts.includes('alt') }
}

function matchesCombo(event: KeyboardEvent, combo: Combo): boolean {
  const mod = IS_MAC ? event.metaKey : event.ctrlKey
  const otherMod = IS_MAC ? event.ctrlKey : event.metaKey
  return event.key.toLowerCase() === combo.key && mod === combo.mod && !otherMod && event.altKey === combo.alt && (!combo.shift || event.shiftKey)
}

function hasModifiers(event: KeyboardEvent): boolean {
  return event.metaKey || event.ctrlKey || event.altKey
}

/** Registers global keyboard shortcuts for as long as the component is mounted. */
export function useHotkeys(bindings: HotkeyBinding[]): void {
  const bindingsRef = useRef(bindings)
  useEffect(() => {
    bindingsRef.current = bindings
  })

  useEffect(() => {
    let pendingPrefix: { key: string; at: number } | null = null

    const onKeyDown = (event: KeyboardEvent) => {
      if (event.isComposing || event.repeat) return
      const editable = isEditable(event.target)
      const key = event.key.toLowerCase()
      const active = bindingsRef.current.filter((b) => b.enabled !== false)

      for (const binding of active) {
        if (binding.keys.includes(' ')) continue
        const combo = parseCombo(binding.keys)
        if (editable && !binding.allowInInputs && !combo.mod) continue
        if (matchesCombo(event, combo)) {
          event.preventDefault()
          binding.handler(event)
          pendingPrefix = null
          return
        }
      }

      if (editable || hasModifiers(event)) {
        pendingPrefix = null
        return
      }

      if (pendingPrefix && event.timeStamp - pendingPrefix.at <= SEQUENCE_WINDOW_MS) {
        const sequence = `${pendingPrefix.key} ${key}`
        pendingPrefix = null
        const binding = active.find((b) => b.keys.toLowerCase() === sequence)
        if (binding) {
          event.preventDefault()
          binding.handler(event)
          return
        }
      }

      const startsSequence = active.some((b) => b.keys.toLowerCase().startsWith(`${key} `))
      pendingPrefix = startsSequence ? { key, at: event.timeStamp } : null
    }

    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [])
}

/** Display label for one key of a binding ("mod" -> ⌘ or Ctrl). */
export function keyLabel(key: string): string {
  switch (key.toLowerCase()) {
    case 'mod':
      return IS_MAC ? '⌘' : 'Ctrl'
    case 'shift':
      return IS_MAC ? '⇧' : 'Shift'
    case 'alt':
      return IS_MAC ? '⌥' : 'Alt'
    case 'enter':
      return '↵'
    case 'escape':
      return 'Esc'
    case 'arrowup':
      return '↑'
    case 'arrowdown':
      return '↓'
    default:
      return key.length === 1 ? key.toUpperCase() : key
  }
}
