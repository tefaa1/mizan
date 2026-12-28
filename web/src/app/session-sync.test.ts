import { describe, expect, it, vi } from 'vitest'
import type { Me } from '@/features/auth/types'
import { createSessionSync, sessionKeyOf } from './session-sync'

function me(tenant: string, user: string): Me {
  return {
    user: { id: user, displayName: user, title: 'Tester', persona: user, app: 'web', locale: 'en' },
    tenant: { id: tenant, name: 'Sandbox', kind: 'SANDBOX', createdAt: '2026-12-14T08:00:00Z' },
    permissions: [],
    personas: [],
  }
}

/** One tab showing `initial`, against an API whose session "another tab" can change. */
function tab(initial: Me | null | undefined) {
  let shown = initial
  let server: Me | null = initial ?? null
  const installed: Array<string | null> = []
  const fetchMe = vi.fn(async () => server)
  const sync = createSessionSync({
    shown: () => shown,
    fetchMe,
    apply: (fresh) => {
      installed.push(sessionKeyOf(fresh))
      shown = fresh
    },
  })
  return {
    sync,
    fetchMe,
    installed,
    shownKey: () => sessionKeyOf(shown),
    show: (next: Me | null) => {
      shown = next
    },
    otherTabSignsIn: (next: Me | null) => {
      server = next
    },
  }
}

describe('session keys', () => {
  it('name a session as tenant:user, like the X-Mizan-Session header', () => {
    expect(sessionKeyOf(me('t1', 'u1'))).toBe('t1:u1')
    expect(sessionKeyOf(null)).toBeNull()
    expect(sessionKeyOf(undefined)).toBeNull()
  })
})

describe('session sync', () => {
  it('leaves the tab alone while the API has the session it shows', async () => {
    const t = tab(me('t1', 'owner'))

    t.sync.observe('t1:owner')
    await t.sync.resync()

    expect(t.fetchMe).toHaveBeenCalledTimes(1)
    expect(t.installed).toEqual([])
  })

  it('follows a persona switch made in another tab', async () => {
    const t = tab(me('t1', 'owner'))
    t.otherTabSignsIn(me('t1', 'accountant'))

    t.sync.observe('t1:accountant')

    await vi.waitFor(() => expect(t.installed).toEqual(['t1:accountant']))
    expect(t.shownKey()).toBe('t1:accountant')
  })

  it('shows the sign-in page when the session ended elsewhere', async () => {
    const t = tab(me('t1', 'owner'))
    t.otherTabSignsIn(null)

    await t.sync.resync() // e.g. after a 401

    expect(t.installed).toEqual([null])
  })

  it('keeps what it shows when the API cannot be reached', async () => {
    const t = tab(me('t1', 'owner'))
    t.fetchMe.mockRejectedValueOnce(new Error('offline'))

    await t.sync.resync()

    expect(t.installed).toEqual([])
    expect(t.shownKey()).toBe('t1:owner')
  })

  it('runs one check at a time and checks once more when asked meanwhile', async () => {
    const t = tab(me('t1', 'owner'))
    let answer!: () => void
    t.fetchMe.mockImplementationOnce(() => new Promise<Me | null>((resolve) => (answer = () => resolve(me('t1', 'owner')))))

    const first = t.sync.resync()
    await vi.waitFor(() => expect(t.fetchMe).toHaveBeenCalledTimes(1))
    const second = t.sync.resync() // focus, a broadcast, a 401: while the first check is out
    expect(t.fetchMe).toHaveBeenCalledTimes(1)
    t.otherTabSignsIn(me('t2', 'owner')) // reset in another tab after the first answer was computed
    answer()
    await Promise.all([first, second])

    expect(t.fetchMe).toHaveBeenCalledTimes(2)
    expect(t.installed).toEqual(['t2:owner'])
  })

  it('does not check again because of the answer to its own check', async () => {
    const t = tab(me('t1', 'owner'))
    t.otherTabSignsIn(me('t1', 'accountant'))
    t.fetchMe.mockImplementation(async () => {
      t.sync.observe('t1:accountant') // the /me answer names its session too
      return me('t1', 'accountant')
    })

    await t.sync.resync()

    expect(t.fetchMe).toHaveBeenCalledTimes(1)
    expect(t.installed).toEqual(['t1:accountant'])
  })

  it('waits while this tab changes the session itself, then finds nothing to do', async () => {
    const t = tab(me('t1', 'owner'))
    t.sync.beginTransition()
    t.otherTabSignsIn(me('t1', 'accountant')) // this tab's own switch, as the API sees it already

    t.sync.observe('t1:accountant')
    await t.sync.resync()
    expect(t.fetchMe).not.toHaveBeenCalled()

    t.show(me('t1', 'accountant')) // the switch installs its result
    t.sync.endTransition()

    await vi.waitFor(() => expect(t.fetchMe).toHaveBeenCalledTimes(1))
    expect(t.installed).toEqual([])
  })

  it('ignores answers until a session is shown', () => {
    const t = tab(undefined)

    t.sync.observe('t1:owner') // the "who am I" query is still loading and will install it

    expect(t.fetchMe).not.toHaveBeenCalled()
  })
})
