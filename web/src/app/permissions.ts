import { t } from '@/i18n'

/**
 * Permission strings of R1 (SPEC 3.4) and R2, exactly as the API sends them in `GET /api/auth/me` `permissions` and checks them
 * in `@PreAuthorize`. The web uses them to hide navigation and to guard routes; the server enforces the same list.
 */
export const PERMISSIONS = [
  'ledger:read',
  'commerce:read',
  'intake:read',
  'settlement:read',
  'banking:read',
  'disputes:read',
  'reports:read',
  'approvals:read',
  'rules:read',
  'audit:read',
  'golive:prepare',
  'golive:approve',
  'intake:upload',
  'templates:author',
  'templates:activate',
  'intake:spotcheck',
  'statements:approve-revision',
  'statements:decide-footing',
  'contracts:manage',
  'bankrules:manage',
  'moneyaccounts:manage',
  'matches:propose',
  'matches:approve',
  'claims:manage',
  'writeoffs:request',
  'writeoffs:approve',
  'claims:accept-rejection',
  'approvals:final',
  'grants:approve',
  'exports:run',
  'admin:users',
  'admin:settings',
  'admin:connectors',
  'demo:reset',
  'demo:clock',
  // R2 (Permission.java, r2-integration 6.1)
  'payables:read',
  'tax:read',
  'tax:prepare',
  'vendors:manage',
  'bankaccounts:verify',
  'bankaccounts:approve',
  'bills:manage',
  'runs:prepare',
  'banklines:code',
  'refunds:request',
  'bills:approve',
  'spend:approve',
  'runs:approve',
  'cashvariance:approve',
  'refunds:approve',
  'payments:release',
  'payments:manage',
  'cash:manage',
  'refunds:pay',
  'portal:spend',
  'portal:supplier',
  'tax:lock',
  'close:read',
  'close:prepare',
  'close:close',
  'periods:reopen',
  'rules:author',
  'journals:create',
  'journals:approve',
  'treasury:read',
  'profitability:read',
  // R3
  'ai:read',
] as const

export type Permission = (typeof PERMISSIONS)[number]

/** One permission, or a list meaning "any of these". Undefined means everyone signed in. */
export type PermissionRule = Permission | readonly Permission[]

/** Whether a session (its `can`) satisfies a rule. */
export function allows(can: (permission: string) => boolean, rule: PermissionRule | undefined): boolean {
  if (rule === undefined) return true
  if (typeof rule === 'string') return can(rule)
  return rule.some((permission) => can(permission))
}

/** Human-readable rule for "no access" panels: "ledger:read" or "admin:users or grants:approve". */
export function describeRule(rule: PermissionRule): string {
  return typeof rule === 'string' ? rule : rule.join(` ${t('common.or')} `)
}
