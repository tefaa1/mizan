/** Permission sets of the back-office and portal personas, mirroring backend platform/security/Role.java (R2). */
const READ = ['ledger:read', 'commerce:read', 'intake:read', 'settlement:read', 'banking:read', 'disputes:read', 'reports:read', 'approvals:read', 'rules:read', 'payables:read', 'tax:read', 'close:read', 'treasury:read', 'ai:read']

export const PERSONA_PERMISSIONS: Record<string, readonly string[]> = {
  owner: [...READ, 'audit:read', 'approvals:final', 'grants:approve', 'demo:reset', 'bankaccounts:approve', 'profitability:read'],
  finance_manager: [
    ...READ,
    'audit:read', 'golive:approve', 'intake:upload', 'templates:author', 'templates:activate', 'intake:spotcheck', 'statements:approve-revision', 'statements:decide-footing', 'contracts:manage', 'bankrules:manage', 'moneyaccounts:manage', 'matches:propose', 'matches:approve', 'claims:manage', 'writeoffs:request', 'writeoffs:approve', 'claims:accept-rejection', 'exports:run', 'demo:reset', 'tax:prepare', 'tax:lock', 'vendors:manage', 'bankaccounts:verify', 'bills:manage', 'runs:prepare', 'banklines:code', 'refunds:request', 'bills:approve', 'spend:approve', 'runs:approve', 'cashvariance:approve', 'refunds:approve', 'payments:release', 'payments:manage', 'close:prepare', 'close:close', 'periods:reopen', 'rules:author', 'journals:create', 'journals:approve', 'profitability:read',
  ],
  accountant: [
    ...READ,
    'audit:read', 'golive:prepare', 'intake:upload', 'matches:propose', 'exports:run', 'demo:reset', 'tax:prepare', 'vendors:manage', 'bankaccounts:verify', 'bills:manage', 'runs:prepare', 'banklines:code', 'refunds:request', 'payments:manage', 'close:prepare', 'journals:create', 'profitability:read',
  ],
  analyst: [
    ...READ,
    'intake:upload', 'templates:author', 'templates:activate', 'intake:spotcheck', 'matches:propose', 'matches:approve', 'claims:manage', 'writeoffs:request', 'demo:reset', 'profitability:read',
  ],
  treasurer: [...READ, 'moneyaccounts:manage', 'demo:reset', 'payments:release', 'payments:manage', 'cash:manage', 'refunds:pay'],
  auditor: [...READ, 'audit:read', 'exports:run', 'demo:reset', 'profitability:read'],
  admin: ['ai:read', 'audit:read', 'admin:users', 'admin:settings', 'admin:connectors', 'demo:reset', 'demo:clock'],
  employee: ['portal:spend'],
  supplier: ['portal:supplier'],
}

export function canOf(persona: keyof typeof PERSONA_PERMISSIONS): (permission: string) => boolean {
  const granted = new Set(PERSONA_PERMISSIONS[persona])
  return (permission) => granted.has(permission)
}
