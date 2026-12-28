import { useInfiniteQuery, useQuery } from '@tanstack/react-query'
import { ChevronDown, ChevronRight, ListTree } from 'lucide-react'
import { useMemo, useState } from 'react'
import { useNavigate, useSearchParams } from 'react-router'
import { BidiText } from '@/components/kit/BidiText'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { MoneyCell } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { StatusChip } from '@/components/kit/StatusChip'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import {
  ACCOUNT_TYPES,
  type AccountNode,
  type AccountType,
  accountsQuery,
  accountTree,
  filterTree,
  glDetailPath,
  matchesAccountQuery,
  trialBalanceQuery,
  visibleNodes,
} from '@/features/ledger/api'
import { NativeSelect, ToolbarField } from '@/features/ledger/controls'
import { BADGE_ICONS } from '@/features/ledger/statuses'
import { t } from '@/i18n'
import { flattenPages } from '@/lib/query'

/**
 * Screen 17: the chart of accounts as a tree (parents before children, ordered by code), English and Arabic names,
 * type and normal side, control-account badges, and each account's balance as of the business date. Enter or a click
 * opens the account's GL detail; the chevron (or Space-free click on it) folds a branch.
 */
export function AccountsPage() {
  const navigate = useNavigate()
  const [params, setParams] = useSearchParams()
  const q = params.get('q') ?? ''
  const typeFilter = params.get('type') as AccountType | null
  const accounts = useInfiniteQuery(accountsQuery)
  const trialBalance = useQuery(trialBalanceQuery({}))
  const [collapsed, setCollapsed] = useState<ReadonlySet<string>>(new Set())

  const tree = useMemo(() => accountTree(flattenPages(accounts.data)), [accounts.data])
  const filtering = q.trim() !== '' || typeFilter !== null
  const filtered = useMemo(
    () => (filtering ? filterTree(tree, (account) => matchesAccountQuery(account, q) && (!typeFilter || account.type === typeFilter)) : tree),
    [tree, filtering, q, typeFilter],
  )
  // While searching every match stays visible: folding applies to the full tree only.
  const rows = filtering ? filtered : visibleNodes(filtered, collapsed)

  const balances = useMemo(() => {
    const map = new Map<string, number>()
    for (const line of trialBalance.data?.lines ?? []) if (line.accountId) map.set(line.accountId, line.balanceMinor ?? 0)
    return map
  }, [trialBalance.data])
  const currency = trialBalance.data?.currency ?? 'EGP'

  const setParam = (key: string, value: string | null) =>
    setParams(
      (current) => {
        const next = new URLSearchParams(current)
        if (value) next.set(key, value)
        else next.delete(key)
        return next
      },
      { replace: true },
    )

  const toggle = (id: string) =>
    setCollapsed((current) => {
      const next = new Set(current)
      if (next.has(id)) next.delete(id)
      else next.add(id)
      return next
    })

  const columns: DataTableColumn<AccountNode>[] = [
    {
      id: 'code',
      header: t('ledger.accounts.col.code'),
      width: 170,
      cell: ({ account, depth, childCount }) => {
        const id = account.id ?? ''
        const isCollapsed = collapsed.has(id)
        return (
          <span className="flex items-center gap-1" style={{ paddingInlineStart: `${depth * 16}px` }} aria-label={t('ledger.accounts.level', { level: depth + 1 })}>
            {childCount > 0 && !filtering ? (
              <Button
                type="button"
                variant="ghost"
                size="icon-xs"
                aria-expanded={!isCollapsed}
                aria-label={isCollapsed ? t('ledger.accounts.expand', { code: account.code ?? '' }) : t('ledger.accounts.collapse', { code: account.code ?? '' })}
                onClick={() => toggle(id)}
                data-testid={`accounts-toggle-${account.code}`}
              >
                {isCollapsed ? <ChevronRight aria-hidden className="rtl:rotate-180" /> : <ChevronDown aria-hidden />}
              </Button>
            ) : (
              <span className="inline-block size-6" aria-hidden />
            )}
            <span className={account.postable === false ? 'code-id font-semibold' : 'code-id'}>{account.code}</span>
          </span>
        )
      },
    },
    {
      id: 'name',
      header: t('ledger.accounts.col.name'),
      minWidth: 200,
      cell: ({ account }) => <BidiText className={account.postable === false ? 'block truncate font-semibold' : 'block truncate'}>{account.nameEn}</BidiText>,
    },
    {
      id: 'nameAr',
      header: t('ledger.accounts.col.nameAr'),
      minWidth: 180,
      cell: ({ account }) => (
        <span lang="ar" dir="auto" className="block truncate font-arabic">
          {account.nameAr}
        </span>
      ),
    },
    {
      id: 'type',
      header: t('ledger.accounts.col.type'),
      width: 150,
      cell: ({ account }) => (
        <span className="text-ink-2">
          {account.type ? t(`ledger.type.${account.type}`) : '—'}
          {account.normalSide ? <span className="text-ink-3"> · {t(`ledger.side.${account.normalSide}`)}</span> : null}
        </span>
      ),
    },
    {
      id: 'flags',
      header: t('ledger.accounts.col.flags'),
      width: 230,
      cell: ({ account }) => (
        <span className="flex flex-wrap items-center gap-1">
          {account.control ? (
            <StatusChip tone="info" icon={BADGE_ICONS.control} label={t('ledger.accounts.control')} title={t('ledger.accounts.controlHint')} data-testid={`accounts-control-${account.code}`} />
          ) : null}
          {account.postable === false ? <StatusChip tone="neutral" label={t('ledger.accounts.header')} /> : null}
          {account.active === false ? <StatusChip tone="neutral" label={t('ledger.accounts.inactive')} /> : null}
          {account.exportable === false && account.postable !== false ? <StatusChip tone="neutral" label={t('ledger.accounts.notExported')} /> : null}
        </span>
      ),
    },
    {
      id: 'balance',
      header: t('ledger.accounts.col.balance'),
      numeric: true,
      width: 160,
      cell: ({ account }) => {
        const balance = account.id ? balances.get(account.id) : undefined
        return balance === undefined ? <span className="text-ink-3">{'—'}</span> : <MoneyCell minor={balance} currency={account.currency ?? currency} showCurrency={false} />
      },
    },
  ]

  return (
    <div>
      <PageHeader eyebrow={t('ledger.eyebrow')} title={t('ledger.accounts.title')} description={t('ledger.accounts.summary')} />
      <div className="mb-3 flex flex-wrap items-center gap-2">
        <Input
          type="search"
          value={q}
          onChange={(event) => setParam('q', event.target.value || null)}
          placeholder={t('ledger.accounts.searchPlaceholder')}
          aria-label={t('ledger.accounts.search')}
          className="h-7 w-64 text-xs"
          data-testid="accounts-search"
        />
        <ToolbarField label={t('ledger.accounts.typeFilter')}>
          <NativeSelect value={typeFilter ?? ''} onChange={(event) => setParam('type', event.target.value || null)} data-testid="accounts-type-filter">
            <option value="">{t('ledger.accounts.allTypes')}</option>
            {ACCOUNT_TYPES.map((type) => (
              <option key={type} value={type}>
                {t(`ledger.type.${type}`)}
              </option>
            ))}
          </NativeSelect>
        </ToolbarField>
        {!filtering ? (
          <>
            <Button variant="ghost" size="sm" onClick={() => setCollapsed(new Set())}>
              {t('ledger.accounts.expandAll')}
            </Button>
            <Button variant="ghost" size="sm" onClick={() => setCollapsed(new Set(tree.filter((node) => node.childCount > 0 && node.depth === 0).map((node) => node.account.id ?? '')))}>
              {t('ledger.accounts.collapseAll')}
            </Button>
          </>
        ) : null}
        <span className="ms-auto text-xs text-ink-3" data-testid="accounts-count">
          {t('ledger.accounts.count', { count: rows.length })}
        </span>
      </div>
      <DataTable
        data-testid="accounts-table"
        label={t('ledger.accounts.tableLabel')}
        columns={columns}
        rows={rows}
        getRowId={(node) => node.account.id ?? node.account.code ?? ''}
        rowTestId={(node) => `accounts-row-${node.account.code}`}
        loading={accounts.isPending}
        error={accounts.error}
        onRetry={() => void accounts.refetch()}
        onRowActivate={(node) => node.account.id && void navigate(glDetailPath(node.account.id))}
        maxHeight="min(74vh, 900px)"
        empty={{
          icon: ListTree,
          title: filtering ? t('ledger.accounts.empty.filteredTitle') : t('ledger.accounts.empty.title'),
          description: filtering ? t('ledger.accounts.empty.filteredDescription') : t('ledger.accounts.empty.description'),
        }}
      />
    </div>
  )
}
