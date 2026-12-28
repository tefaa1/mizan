import { useSyncExternalStore } from 'react'

/**
 * One shared clock tick for every relative timestamp on screen ("3 minutes ago"), instead of one timer
 * per table cell. Ticks every 15 s while at least one component listens.
 */
const TICK_MS = 15_000
const listeners = new Set<() => void>()
let timer: ReturnType<typeof setInterval> | undefined
let now = Date.now()

function tick() {
  now = Date.now()
  for (const listener of listeners) listener()
}

function subscribe(listener: () => void): () => void {
  listeners.add(listener)
  if (timer === undefined) {
    timer = setInterval(tick, TICK_MS)
    // The snapshot may be stale after an idle period: refresh it right away.
    if (Date.now() - now > 1_000) queueMicrotask(tick)
  }
  return () => {
    listeners.delete(listener)
    if (listeners.size === 0 && timer !== undefined) {
      clearInterval(timer)
      timer = undefined
    }
  }
}

const getSnapshot = () => now

/** Current epoch millis, refreshed every 15 s. */
export function useNow(): number {
  return useSyncExternalStore(subscribe, getSnapshot, getSnapshot)
}
