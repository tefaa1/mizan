/** Routes of the web app (SPEC 7, screen numbers from PRODUCT 10.4). */
export const ROUTES = {
  landing: '/',
  login: '/login',
  proof: '/proof',
  cockpit: '/app', // 2
  approvals: '/app/approvals', // 3
  goLive: '/app/go-live', // 4
  orders: '/app/orders', // 5
  order: (orderId: string) => `/app/orders/${orderId}`, // 6
  imports: '/app/imports', // 7
  mapper: (importFileId: string) => `/app/imports/${importFileId}/map`, // 8
  statement: (statementId: string) => `/app/statements/${statementId}`, // 9
  providers: '/app/providers', // 10
  workbench: '/app/workbench', // 11
  moneyAccounts: '/app/money-accounts', // 12
  reconciliation: '/app/reconciliation', // 13
  exceptions: '/app/exceptions', // 14
  claim: (claimId: string) => `/app/claims/${claimId}`, // 15
  evidencePack: (claimId: string) => `/app/claims/${claimId}/evidence`, // 16 (print view, outside the shell)
  accounts: '/app/accounts', // 17
  journals: '/app/journals', // 18
  journal: (journalId: string) => `/app/journals/${journalId}`, // 18
  trialBalance: '/app/trial-balance', // 19
  reports: '/app/reports', // 20
  postingRules: '/app/posting-rules', // 21
  exports: '/app/exports', // 22
  settings: '/app/settings', // 23
  users: '/app/users', // 24
  audit: '/app/audit', // 25
  integrations: '/app/integrations', // 26
} as const

/** A path pattern for `toHaveURL`: the route, optionally followed by a query string or hash. */
export function routePattern(path: string): RegExp {
  const escaped = path.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
  return new RegExp(`^[a-z]+://[^/]+${escaped}(?:[?#].*)?$`)
}
