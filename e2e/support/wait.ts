import { setTimeout as sleep } from 'node:timers/promises'
import { JOB_TIMEOUT_MS, POLL_INTERVALS_MS } from './env'

export type EventuallyOptions = {
  /** What is being waited for, for the failure message. */
  message: string
  timeout?: number
}

/**
 * Reads until `accept` holds and returns the accepted value: for background work (file pipeline, posting worker,
 * auto-match, detectors) whose result the API shows a little later. Errors thrown by `read` count as "not yet" and are
 * reported if the time runs out, with the last value read.
 */
export async function eventually<T>(
  read: () => Promise<T>,
  accept: (value: T) => boolean,
  options: EventuallyOptions,
): Promise<T> {
  const timeout = options.timeout ?? JOB_TIMEOUT_MS
  const deadline = Date.now() + timeout
  let last: { value: T } | undefined
  let lastError: unknown
  for (let attempt = 0; ; attempt += 1) {
    try {
      const value = await read()
      last = { value }
      lastError = undefined
      if (accept(value)) return value
    } catch (error) {
      lastError = error
    }
    if (Date.now() >= deadline) {
      const lastValue = last ? truncate(safeJson(last.value)) : 'nothing read'
      const cause = lastError instanceof Error ? `; last error: ${lastError.message}` : ''
      throw new Error(`Timed out after ${timeout} ms waiting for ${options.message}; last value: ${lastValue}${cause}`)
    }
    await sleep(POLL_INTERVALS_MS[Math.min(attempt, POLL_INTERVALS_MS.length - 1)])
  }
}

function safeJson(value: unknown): string {
  try {
    return JSON.stringify(value) ?? String(value)
  } catch {
    return String(value)
  }
}

function truncate(text: string, max = 600): string {
  return text.length > max ? `${text.slice(0, max)}...` : text
}

/** Reads a list until one item matches `predicate` and returns that item. */
export async function eventuallyFind<T>(
  read: () => Promise<readonly T[]>,
  predicate: (item: T) => boolean,
  options: EventuallyOptions,
): Promise<T> {
  const list = await eventually(read, (items) => items.some(predicate), options)
  return list.find(predicate) as T
}
