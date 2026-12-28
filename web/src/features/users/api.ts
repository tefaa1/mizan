import { useMutation, useQueryClient } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { api } from '@/lib/api'
import { pagedQuery } from '@/lib/query'

/** Generated contract types (platform.md 17). */
export type User = components['schemas']['UserDto']
export type RoleGrant = components['schemas']['RoleGrantDto']
export type NewRoleGrant = components['schemas']['NewRoleGrant']
export type RevokeRoleGrant = components['schemas']['RevokeRoleGrant']

/** The R1 back-office roles (SPEC 3.4); the API answers 400 `unknown_role` with `knownRoles` for anything else. */
export const ROLES = ['owner', 'finance_manager', 'accountant', 'analyst', 'treasurer', 'auditor', 'admin'] as const
export type Role = (typeof ROLES)[number]

/**
 * Roles holding an approval permission (`*` in SPEC 3.4): granting one opens a ROLE_GRANT approval and the grant stays
 * PENDING until the owner decides. The answer's `state` is what counts; this only sets expectations in the dialog.
 */
export const APPROVAL_ROLES: ReadonlySet<string> = new Set(['owner', 'finance_manager', 'analyst'])

export const usersKeys = {
  all: ['users'] as const,
  list: ['users', 'list'] as const,
}

export const usersQuery = pagedQuery<User>(usersKeys.list, '/api/users', { size: 100 })

/** Grants worth showing: active and pending first, then the ended ones. */
export function sortGrants(grants: readonly RoleGrant[]): RoleGrant[] {
  const rank = (state: string | undefined) => (state === 'ACTIVE' ? 0 : state === 'PENDING' ? 1 : 2)
  return [...grants].sort((a, b) => rank(a.state) - rank(b.state) || (a.role ?? '').localeCompare(b.role ?? ''))
}

export function isOpenGrant(grant: RoleGrant): boolean {
  return grant.state === 'ACTIVE' || grant.state === 'PENDING'
}

function useInvalidateUsers() {
  const queryClient = useQueryClient()
  return () => Promise.all([queryClient.invalidateQueries({ queryKey: usersKeys.all }), queryClient.invalidateQueries({ queryKey: ['approvals'] })])
}

/** POST /api/role-grants: ACTIVE at once, or PENDING with a ROLE_GRANT approval for approval and money roles. */
export function useGrantRole() {
  const invalidate = useInvalidateUsers()
  return useMutation({
    mutationFn: (body: NewRoleGrant) => api.post<RoleGrant>('/api/role-grants', body),
    meta: { silentError: true },
    onSettled: invalidate,
  })
}

/** POST /api/role-grants/{id}/revoke {reason}: ACTIVE or PENDING grants (a pending one's approval is cancelled). */
export function useRevokeGrant() {
  const invalidate = useInvalidateUsers()
  return useMutation({
    mutationFn: ({ id, reason }: { id: string; reason: string }) =>
      api.post<RoleGrant>(`/api/role-grants/${encodeURIComponent(id)}/revoke`, { reason } satisfies RevokeRoleGrant),
    meta: { silentError: true },
    onSettled: invalidate,
  })
}
