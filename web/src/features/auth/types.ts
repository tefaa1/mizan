import { type MessageKey, t } from '@/i18n'

/** Contracts of the platform auth endpoints (SPEC 3.5; backend app.mizan.platform.security / .demo). */

/** Which app a persona uses. SPEC values are 'backoffice' and 'portal'; the Sanf port still sends 'web' and 'mobile'. */
export type AppKind = 'backoffice' | 'portal'

/** The `app` value as the API sends it (normalise with {@link appKindOf}). */
export type RawAppKind = AppKind | 'web' | 'mobile' | (string & {})

export function appKindOf(app: RawAppKind | null | undefined): AppKind {
  return app === 'portal' || app === 'mobile' ? 'portal' : 'backoffice'
}

/** GET /api/auth/personas item (from the SEED tenant's app_user rows). */
export type Persona = {
  key: string
  displayName: string
  title: string
  description: string
  app: RawAppKind
  /** False: listed but not usable yet (portal personas until R2a). Absent: back-office personas are available. */
  available?: boolean
}

export function personaAvailable(persona: Persona): boolean {
  return persona.available ?? appKindOf(persona.app) === 'backoffice'
}

export type TenantKind = 'SEED' | 'SANDBOX' | 'REAL'

/** GET /api/auth/me, also returned by POST /api/auth/demo-login. */
export type Me = {
  user: {
    id: string
    displayName: string
    title: string
    persona: string
    app: RawAppKind
    locale: string
  }
  tenant: {
    id: string
    name: string
    kind: TenantKind
    createdAt: string
  }
  permissions: string[]
  personas: Persona[]
}

export function isMe(value: unknown): value is Me {
  if (!value || typeof value !== 'object') return false
  const candidate = value as Partial<Me>
  return typeof candidate.user?.id === 'string' && typeof candidate.tenant?.id === 'string' && Array.isArray(candidate.permissions)
}

/** Where a persona's app lives: the back office at /app, the portal at /portal (a placeholder until R2a). */
export function homePathFor(app: RawAppKind): string {
  return appKindOf(app) === 'portal' ? '/portal' : '/app'
}

/** Only follow `?next=` into the app that belongs to the persona (no open redirects). */
export function safeNextPath(next: string | null | undefined, app: RawAppKind): string {
  const home = homePathFor(app)
  if (!next || !next.startsWith('/') || next.startsWith('//')) return home
  return next === home || next.startsWith(`${home}/`) || next.startsWith(`${home}?`) ? next : home
}

/** "Sandbox of Sahra Botanicals (fictional)" -> "Sahra Botanicals (fictional)". */
export function tenantDisplayName(name: string): string {
  return name.replace(/^Sandbox of\s+/i, '')
}

const KIND_LABEL = { SANDBOX: 'auth.tenantKind.SANDBOX', SEED: 'auth.tenantKind.SEED', REAL: 'auth.tenantKind.REAL' } as const satisfies Record<TenantKind, MessageKey>

export function tenantKindLabel(kind: TenantKind): string {
  return kind in KIND_LABEL ? t(KIND_LABEL[kind]) : kind
}

/** Seed order of the personas (back office first, then portal), used when the API order differs. */
const PERSONA_ORDER = ['owner', 'finance_manager', 'accountant', 'analyst', 'treasurer', 'auditor', 'admin', 'employee', 'supplier']

export function sortPersonas(personas: readonly Persona[]): Persona[] {
  const rank = (persona: Persona) => {
    const index = PERSONA_ORDER.indexOf(persona.key)
    return (appKindOf(persona.app) === 'portal' ? 100 : 0) + (index === -1 ? 50 : index)
  }
  return [...personas].sort((a, b) => rank(a) - rank(b))
}

export type PersonaGroup = { app: AppKind; personas: Persona[] }

/** Back-office personas first, then portal personas; empty groups are dropped. */
export function groupPersonas(personas: readonly Persona[]): PersonaGroup[] {
  const sorted = sortPersonas(personas)
  const groups: PersonaGroup[] = [
    { app: 'backoffice', personas: sorted.filter((persona) => appKindOf(persona.app) === 'backoffice') },
    { app: 'portal', personas: sorted.filter((persona) => appKindOf(persona.app) === 'portal') },
  ]
  return groups.filter((group) => group.personas.length > 0)
}
