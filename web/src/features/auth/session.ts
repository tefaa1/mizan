import { createContext, useContext } from 'react'
import type { Me, Persona } from '@/features/auth/types'

/** The signed-in session as seen by every component under RequireAuth. */
export type Session = {
  me: Me
  /** The persona card of the current user (from me.personas). */
  persona: Persona | undefined
  can: (permission: string) => boolean
}

export const SessionContext = createContext<Session | null>(null)

export function createSession(me: Me): Session {
  const granted = new Set(me.permissions)
  return {
    me,
    persona: me.personas.find((persona) => persona.key === me.user.persona),
    can: (permission) => granted.has(permission),
  }
}

/** Current session; only valid below RequireAuth (throws elsewhere, which is a programming error). */
export function useSession(): Session {
  const session = useContext(SessionContext)
  if (!session) throw new Error('useSession() must be used inside <RequireAuth>')
  return session
}
