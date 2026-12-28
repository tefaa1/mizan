import { focusManager, type QueryClient } from '@tanstack/react-query'
import { toast } from 'sonner'
import { authApi, authKeys } from '@/features/auth/api'
import type { Me } from '@/features/auth/types'
import { setSessionKeyProvider, setSessionObserver, setUnauthorizedListener } from '@/lib/api'

/**
 * Keeps every tab on the session the API actually has.
 *
 * The session cookie belongs to the browser, not to a tab: a persona switch, a demo reset or a sign-out
 * in one tab changes the session of all the others. Without this, another tab would keep showing persona
 * A (her permissions, her sandbox's data) while its requests act as persona B. So:
 * - every write states the session this tab shows (`X-Mizan-Session`); the API refuses a write meant for
 *   another session (409 `session_changed`) instead of performing it as the new one;
 * - every answer names its session; when that is not the one shown, the tab asks `/api/auth/me` and
 *   installs the result: another persona or sandbox resets the cached data, no session shows the login;
 * - a tab that changes the session tells the others at once (BroadcastChannel), and a tab that comes
 *   back into focus checks again.
 * While this tab itself signs in, switches, resets or signs out, checks wait until it has finished.
 */

/** `<tenantId>:<userId>`, the way the API's `X-Mizan-Session` header names a session. */
export function sessionKeyOf(me: Me | null | undefined): string | null {
  return me ? `${me.tenant.id}:${me.user.id}` : null
}

export type SessionSyncDeps = {
  /** The session this tab shows: undefined while it is still loading, null when signed out. */
  shown: () => Me | null | undefined
  /** Asks the API who is signed in now (null: nobody). */
  fetchMe: () => Promise<Me | null>
  /** Installs a session that differs from the one shown. */
  apply: (fresh: Me | null, previous: Me | null | undefined) => void
}

export type SessionSync = {
  /** Compares the shown session with the API's and installs the API's when they differ. */
  resync: () => Promise<void>
  /** Reports the session that answered a request (the `X-Mizan-Session` response header). */
  observe: (answeredAs: string) => void
  /** This tab starts changing the session itself: checks wait until {@link SessionSync.endTransition}. */
  beginTransition: () => void
  endTransition: () => void
}

/** The sync logic without the browser: one check at a time, re-run when asked again meanwhile. */
export function createSessionSync({ shown, fetchMe, apply }: SessionSyncDeps): SessionSync {
  let inFlight: Promise<void> | undefined
  let rerun = false
  let observedDuringRun: string | null = null
  let transitions = 0
  let deferred = false

  const shownKey = () => sessionKeyOf(shown())

  async function checkOnce(): Promise<void> {
    let fresh: Me | null
    try {
      fresh = await fetchMe()
    } catch {
      // Offline or the API is restarting: keep what is shown; the next answer or focus checks again.
      return
    }
    if (transitions > 0) {
      deferred = true // this tab began signing in meanwhile: its result wins, check again afterwards
      return
    }
    const previous = shown()
    if (sessionKeyOf(previous) !== sessionKeyOf(fresh)) apply(fresh, previous)
  }

  function resync(): Promise<void> {
    if (transitions > 0) {
      deferred = true
      return Promise.resolve()
    }
    if (inFlight) {
      rerun = true
      return inFlight
    }
    // Starts on the next microtask, so the check counts as in flight before any of its code runs.
    const run = Promise.resolve().then(async () => {
      try {
        do {
          rerun = false
          observedDuringRun = null
          await checkOnce()
        } while (transitions === 0 && (rerun || (observedDuringRun !== null && observedDuringRun !== shownKey())))
      } finally {
        inFlight = undefined
      }
    })
    inFlight = run
    return run
  }

  function observe(answeredAs: string) {
    // Nothing installed yet: the "who am I" query that is loading will show whatever the API says.
    if (shown() === undefined || answeredAs === shownKey()) return
    if (inFlight) {
      // Possibly the answer of the check in flight itself: decide once it has installed its result.
      observedDuringRun = answeredAs
      return
    }
    void resync()
  }

  return {
    resync,
    observe,
    beginTransition: () => {
      transitions += 1
    },
    endTransition: () => {
      transitions = Math.max(0, transitions - 1)
      if (transitions === 0 && deferred) {
        deferred = false
        void resync()
      }
    },
  }
}

// ---------------------------------------------------------------------------------------------------------
// The browser's instance

const CHANNEL_NAME = 'mizan-session'

let instance: SessionSync | undefined
let channel: BroadcastChannel | undefined

/** Wires the sync into the API client, the query cache, the other tabs and window focus. Call once. */
export function installSessionSync(queryClient: QueryClient): SessionSync {
  if (instance) return instance
  const sync = createSessionSync({
    shown: () => queryClient.getQueryData<Me | null>(authKeys.me),
    fetchMe: authApi.me,
    apply: (fresh, previous) => {
      queryClient.setQueryData(authKeys.me, fresh)
      if (fresh === null) {
        if (previous) toast.info('Your session ended', { description: 'Pick a persona to continue.' })
        return
      }
      // Another persona or sandbox: nothing cached under the previous one may be shown as this one's.
      void queryClient.resetQueries({ predicate: (query) => query.queryKey[0] !== authKeys.all[0] })
      if (previous) {
        toast.info(`Now working as ${fresh.user.displayName}`, {
          description: 'The session changed in another tab; this tab follows it.',
        })
      }
    },
  })
  instance = sync

  setSessionKeyProvider(() => sessionKeyOf(queryClient.getQueryData<Me | null>(authKeys.me)))
  setSessionObserver(sync.observe)
  // A 401 means the session this request carried is gone; /me says whether another one took its place.
  setUnauthorizedListener(() => void sync.resync())

  if (typeof BroadcastChannel !== 'undefined') {
    channel = new BroadcastChannel(CHANNEL_NAME)
    channel.onmessage = () => void sync.resync()
  }
  focusManager.subscribe((focused) => {
    if (focused) void sync.resync()
  })
  return sync
}

/** Brackets a sign-in, persona switch, reset or sign-out made by this tab (see {@link SessionSync}). */
export const sessionTransition = {
  begin: () => instance?.beginTransition(),
  end: () => instance?.endTransition(),
}

/** Tells the other tabs that this tab changed the session, so they check now rather than on their next request. */
export function announceSessionChange(): void {
  channel?.postMessage('changed')
}

/** Asks the API who is signed in and follows it (e.g. after a write was refused with `session_changed`). */
export function resyncSession(): Promise<void> {
  return instance?.resync() ?? Promise.resolve()
}
