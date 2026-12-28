import type { components } from '@/api/schema'
import { tOr } from '@/i18n'
import type { QueryParams } from '@/lib/api'
import { apiQuery, cursorQuery, pagedQuery } from '@/lib/query'

/** Generated contract types (ledger.md 13, `web/src/api/openapi.json`). */
export type LedgerAccount = components['schemas']['LedgerAccountDto']
export type AccountType = NonNullable<LedgerAccount['type']>
export type FiscalPeriod = components['schemas']['FiscalPeriodDto']
export type JournalSummary = components['schemas']['JournalSummaryDto']
export type Journal = components['schemas']['JournalDto']
export type JournalLine = components['schemas']['JournalLineDto']
export type JournalKind = NonNullable<Journal['kind']>
export type GlDetailLine = components['schemas']['GlDetailLineDto']
export type TrialBalance = components['schemas']['TrialBalanceDto']
export type TrialBalanceLine = components['schemas']['TrialBalanceLineDto']

export const ACCOUNT_TYPES: readonly AccountType[] = ['ASSET', 'LIABILITY', 'EQUITY', 'INCOME', 'EXPENSE']
export const JOURNAL_KINDS: readonly JournalKind[] = ['RULE', 'REVERSAL', 'ADJUSTMENT']
/** Modules that post journals in R1 (the `sourceModule` filter). */
export const SOURCE_MODULES = ['commerce', 'settlement', 'banking', 'disputes', 'ledger'] as const

export function moduleLabel(module: string | undefined | null): string {
  return module ? tOr(`ledger.module.${module}`, module) : '—'
}

export const ledgerKeys = {
  all: ['ledger'] as const,
  accounts: ['ledger', 'accounts'] as const,
  periods: ['ledger', 'periods'] as const,
  journals: (query: QueryParams) => ['ledger', 'journals', query] as const,
  journal: (id: string) => ['ledger', 'journal', id] as const,
  trialBalance: (query: QueryParams) => ['ledger', 'trial-balance', query] as const,
  glDetail: (query: QueryParams) => ['ledger', 'gl-detail', query] as const,
}

/** The whole chart in one page (ledger.md: size up to 1000, ordered by code). */
export const accountsQuery = pagedQuery<LedgerAccount>(ledgerKeys.accounts, '/api/accounts', { size: 1000, query: { includeInactive: true } })

export const periodsQuery = pagedQuery<FiscalPeriod>(ledgerKeys.periods, '/api/periods', { size: 100 })

/** Journal filters kept in the URL (`/app/journals?periodId=...&late=true`). */
export const JOURNAL_FILTER_KEYS = ['periodId', 'from', 'to', 'kind', 'sourceModule', 'businessEventId', 'late', 'q'] as const
export type JournalFilterKey = (typeof JOURNAL_FILTER_KEYS)[number]

/** Keyset pages, newest first (`created_at desc, id desc`), 100 per page. */
export function journalsQuery(query: QueryParams) {
  return cursorQuery<JournalSummary>(ledgerKeys.journals(query), '/api/journals', { query: { ...query, limit: 100 } })
}

export function journalQuery(id: string) {
  return apiQuery<Journal>(ledgerKeys.journal(id), `/api/journals/${encodeURIComponent(id)}`)
}

/** `asOf` empty = the business date (server default). */
export function trialBalanceQuery(query: { asOf?: string | null; includeZero?: boolean }) {
  const params: QueryParams = { asOf: query.asOf || undefined, includeZero: query.includeZero || undefined }
  return apiQuery<TrialBalance>(ledgerKeys.trialBalance(params), '/api/ledger/trial-balance', { query: params })
}

export function glDetailQuery(query: { accountId: string; from?: string | null; to?: string | null; openItemKey?: string | null }) {
  const params: QueryParams = { accountId: query.accountId, from: query.from || undefined, to: query.to || undefined, openItemKey: query.openItemKey || undefined }
  return cursorQuery<GlDetailLine>(ledgerKeys.glDetail(params), '/api/ledger/gl-detail', { query: { ...params, limit: 200 } })
}

// ---------------------------------------------------------------------------------------------------------------
// Chart of accounts as a tree

export type AccountNode = { account: LedgerAccount; depth: number; childCount: number; path: string[] }

/**
 * Orders the chart depth-first (parents before children, siblings by code) and gives each account its depth. An
 * account whose parent is missing (filtered out or inactive) becomes a root, so nothing disappears.
 */
export function accountTree(accounts: readonly LedgerAccount[]): AccountNode[] {
  const byId = new Map<string, LedgerAccount>()
  for (const account of accounts) if (account.id) byId.set(account.id, account)
  const children = new Map<string | null, LedgerAccount[]>()
  for (const account of accounts) {
    const parent = account.parentId && byId.has(account.parentId) && account.parentId !== account.id ? account.parentId : null
    const list = children.get(parent) ?? []
    list.push(account)
    children.set(parent, list)
  }
  const byCode = (a: LedgerAccount, b: LedgerAccount) => (a.code ?? '').localeCompare(b.code ?? '', 'en', { numeric: true })
  const out: AccountNode[] = []
  const seen = new Set<string>()
  const walk = (parent: string | null, depth: number, path: string[]) => {
    for (const account of [...(children.get(parent) ?? [])].sort(byCode)) {
      const id = account.id ?? account.code ?? ''
      if (seen.has(id)) continue
      seen.add(id)
      out.push({ account, depth, childCount: children.get(account.id ?? null)?.length ?? 0, path })
      if (account.id) walk(account.id, depth + 1, [...path, account.id])
    }
  }
  walk(null, 0, [])
  return out
}

/** Keeps the accounts matching `filter` plus every ancestor, so a match is shown in its place in the tree. */
export function filterTree(nodes: readonly AccountNode[], filter: (account: LedgerAccount) => boolean): AccountNode[] {
  const keep = new Set<string>()
  for (const node of nodes) {
    if (!filter(node.account)) continue
    if (node.account.id) keep.add(node.account.id)
    for (const ancestor of node.path) keep.add(ancestor)
  }
  return nodes.filter((node) => node.account.id && keep.has(node.account.id))
}

/** Hides the descendants of collapsed accounts. */
export function visibleNodes(nodes: readonly AccountNode[], collapsed: ReadonlySet<string>): AccountNode[] {
  if (collapsed.size === 0) return [...nodes]
  return nodes.filter((node) => !node.path.some((ancestor) => collapsed.has(ancestor)))
}

export function matchesAccountQuery(account: LedgerAccount, q: string): boolean {
  const needle = q.trim().toLowerCase()
  if (!needle) return true
  return (
    (account.code ?? '').toLowerCase().startsWith(needle) ||
    (account.nameEn ?? '').toLowerCase().includes(needle) ||
    (account.nameAr ?? '').includes(q.trim()) ||
    (account.systemKey ?? '').toLowerCase().includes(needle)
  )
}

// ---------------------------------------------------------------------------------------------------------------
// Journals

/** Sum of a column of minor amounts (journal lines are well inside 2^53 per journal; BigInt keeps it exact anyway). */
export function sumColumn<T>(rows: readonly T[], pick: (row: T) => number | undefined | null): number {
  let total = 0n
  for (const row of rows) total += BigInt(pick(row) ?? 0)
  return Number(total)
}

/**
 * Where the document that posted a journal lives in the app, when it has a screen of its own. Unknown sources have
 * no link; the journal still shows module, type and id.
 */
export function sourcePath(sourceModule: string | undefined, sourceType: string | undefined, sourceId: string | undefined): string | null {
  if (!sourceId) return null
  const type = (sourceType ?? '').toUpperCase()
  const id = encodeURIComponent(sourceId)
  if (type === 'ORDER' || type === 'SALES_ORDER') return `/app/orders/${id}`
  if (type === 'STATEMENT' || type === 'REMITTANCE_STATEMENT' || type === 'BANK_STATEMENT') return `/app/statements/${id}`
  if (type === 'CLAIM') return `/app/claims/${id}`
  if (type === 'EXCEPTION') return `/app/exceptions?exception=${id}`
  if (type === 'MATCH_GROUP' || type === 'BANK_MATCH' || type === 'BANK_LINE') return '/app/workbench'
  if (type === 'LEGAL_ENTITY' || type === 'GO_LIVE' || (sourceModule === 'ledger' && type.includes('OPENING'))) return '/app/go-live'
  return null
}

export function glDetailPath(accountId: string, query: { from?: string | null; to?: string | null; openItemKey?: string | null } = {}): string {
  const params = new URLSearchParams()
  if (query.from) params.set('from', query.from)
  if (query.to) params.set('to', query.to)
  if (query.openItemKey) params.set('openItemKey', query.openItemKey)
  const qs = params.toString()
  return `/app/trial-balance/${encodeURIComponent(accountId)}${qs ? `?${qs}` : ''}`
}

/** r2b L1: POST /api/journals (manual journal, MANUAL_JOURNAL approval). */
export type ManualJournalRequest = components['schemas']['ManualJournalRequest']
export type ManualJournalSubmission = components['schemas']['ManualJournalSubmission']

/** "1,234.50" -> 123450 (two decimals); anything unreadable is 0. */
export function toMinor(text: string): number {
  const clean = text.replace(/[,\s]/g, '')
  if (!/^\d+(\.\d{0,2})?$/.test(clean)) return 0
  const [whole, fraction = ''] = clean.split('.')
  return Number(whole) * 100 + Number(fraction.padEnd(2, '0'))
}
