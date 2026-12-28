import { useInfiniteQuery, useMutation, useQueryClient } from '@tanstack/react-query'
import { FilePlus2, Landmark, Power, Scale } from 'lucide-react'
import { type FormEvent, type ReactNode, useState } from 'react'
import { Link } from 'react-router'
import { toast } from 'sonner'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { CodeId } from '@/components/kit/CodeId'
import { ConfirmDialog } from '@/components/kit/ConfirmDialog'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { Drawer } from '@/components/kit/Drawer'
import { MoneyCell } from '@/components/kit/Money'
import { Num } from '@/components/kit/Num'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { Spinner } from '@/components/ui/spinner'
import { useSession } from '@/features/auth/session'
import { t } from '@/i18n'
import { ProblemError } from '@/lib/api'
import { minorToInputString, parseMoneyToMinor } from '@/lib/money'
import { flattenPages, pagedTotal } from '@/lib/query'
import {
  type BankCategory,
  bankingApi,
  bankingKeys,
  type BankRuleDto,
  bankRulesQuery,
  type CreateBankRuleRequest,
  type MoneyAccountDto,
  moneyAccountsQuery,
  type RuleDirection,
} from './api'
import { ACCOUNT_STATUS, categoryLabel, RULE_STATUS } from './statuses'
import { ruleConditions } from './rules'
import { SELECT_CLASS } from './ui'
import { reconciliationPath } from './reconciliation-model'

const CATEGORIES: BankCategory[] = ['BANK_CHARGES', 'OWN_TRANSFER', 'SYSTEM_OF_RECORD']
const DIRECTIONS: RuleDirection[] = ['IN', 'OUT', 'ANY']

/**
 * Screen 12 (PRODUCT 10.4): money accounts with their balance and last statement, and the bank rules that categorize
 * lines (conditions, versions and activation; a new version is a DRAFT until activated, docs/spec/banking.md 4.3).
 */
export function MoneyAccountsPage() {
  const session = useSession()
  const canManageRules = session.can('bankrules:manage')
  const queryClient = useQueryClient()
  const accountsQ = useInfiniteQuery(moneyAccountsQuery())
  const rulesQ = useInfiniteQuery(bankRulesQuery())
  const accounts = flattenPages(accountsQ.data)
  const rules = flattenPages(rulesQ.data)
  const [editing, setEditing] = useState<{ base?: BankRuleDto } | null>(null)
  const [activating, setActivating] = useState<BankRuleDto | null>(null)

  const accountName = (id: string | undefined) => accounts.find((account) => account.id === id)?.code

  const accountColumns: DataTableColumn<MoneyAccountDto>[] = [
    { id: 'code', header: t('banking.accounts.code'), width: 120, cell: (row) => <CodeId value={row.code ?? ""} /> },
    {
      id: 'name',
      header: t('banking.accounts.name'),
      cell: (row) => (
        <span className="grid">
          <BidiText className="truncate">{row.name ?? ''}</BidiText>
          {row.bankName ? <BidiText className="truncate text-xs text-ink-3">{row.bankName}</BidiText> : null}
        </span>
      ),
    },
    { id: 'kind', header: t('banking.accounts.kind'), width: 100, cell: (row) => t(`banking.accountKind.${row.kind ?? 'BANK'}`) },
    {
      id: 'balance',
      header: t('banking.accounts.balance'),
      numeric: true,
      width: 160,
      cell: (row) => (
        <MoneyCell
          minor={row.lastClosingBalanceMinor ?? row.openingBalanceMinor ?? 0}
          currency={row.currency ?? 'EGP'}
          data-testid={`money-accounts-balance-${row.code?.toLowerCase()}`}
        />
      ),
    },
    {
      id: 'lastStatement',
      header: t('banking.accounts.lastStatement'),
      width: 130,
      cell: (row) => (row.lastStatementEndDate ? <BusinessDate value={row.lastStatementEndDate} /> : <span className="text-ink-3">{t('banking.accounts.noStatement')}</span>),
    },
    { id: 'unmatched', header: t('banking.accounts.unmatched'), numeric: true, width: 100, cell: (row) => <Num value={row.unmatchedCount ?? 0} /> },
    { id: 'proposed', header: t('banking.accounts.proposed'), numeric: true, width: 100, cell: (row) => <Num value={row.proposedCount ?? 0} /> },
    {
      id: 'gap',
      header: t('banking.accounts.gap'),
      numeric: true,
      width: 140,
      cell: (row) => (row.statementGapMinor ? <MoneyCell minor={row.statementGapMinor} currency={row.currency ?? 'EGP'} /> : <span className="text-ink-3">{t('banking.accounts.noGap')}</span>),
    },
    { id: 'state', header: t('banking.accounts.state'), width: 100, cell: (row) => <StatusChip {...statusChipProps(ACCOUNT_STATUS, row.state ?? '')} /> },
    {
      id: 'reconcile',
      header: t('banking.accounts.reconcile'),
      width: 120,
      cell: (row) => (
        <Link to={reconciliationPath(row.id ?? '')} className="inline-flex items-center gap-1 text-money underline-offset-2 hover:underline" data-testid={`money-accounts-reconcile-${row.code?.toLowerCase()}`}>
          <Scale aria-hidden className="size-3.5" />
          {t('banking.accounts.reconcileLink')}
        </Link>
      ),
    },
  ]

  const ruleColumns: DataTableColumn<BankRuleDto>[] = [
    {
      id: 'code',
      header: t('banking.rules.code'),
      width: 170,
      cell: (row) => (
        <span className="flex items-center gap-1.5">
          <CodeId value={row.code ?? ""} />
          <span className="text-xs text-ink-3">{t('banking.rules.version', { version: row.ruleVersion ?? 1 })}</span>
        </span>
      ),
    },
    { id: 'name', header: t('banking.rules.name'), cell: (row) => <BidiText className="truncate">{row.name ?? ''}</BidiText> },
    { id: 'category', header: t('banking.rules.category'), width: 150, cell: (row) => categoryLabel(row.category) },
    {
      id: 'conditions',
      header: t('banking.rules.conditions'),
      minWidth: 240,
      cell: (row) => (
        <span className="grid text-xs" dir="auto">
          {ruleConditions(row).map((condition) => (
            <span key={condition} className="truncate">
              {condition}
            </span>
          ))}
          {row.moneyAccountId ? <span className="text-ink-3">{t('banking.rules.onlyAccount', { account: accountName(row.moneyAccountId) ?? '' })}</span> : null}
        </span>
      ),
    },
    { id: 'priority', header: t('banking.rules.priority'), numeric: true, width: 80, cell: (row) => <Num value={row.priority ?? 0} /> },
    { id: 'lines', header: t('banking.rules.lines'), numeric: true, width: 90, cell: (row) => <Num value={row.categorizedLines ?? 0} /> },
    { id: 'state', header: t('banking.rules.state'), width: 120, cell: (row) => <StatusChip {...statusChipProps(RULE_STATUS, row.state ?? '')} data-testid={`bank-rules-state-${row.id}`} /> },
    {
      id: 'actions',
      header: t('banking.rules.actions'),
      width: 190,
      cell: (row) =>
        canManageRules ? (
          <span className="flex gap-1.5">
            {row.state === 'DRAFT' ? (
              <Button type="button" size="sm" data-testid={`bank-rules-activate-${row.id}`} onClick={() => setActivating(row)}>
                <Power aria-hidden />
                {t('banking.rules.activate')}
              </Button>
            ) : null}
            {row.state === 'ACTIVE' ? (
              <Button type="button" size="sm" variant="outline" data-testid={`bank-rules-new-version-${row.id}`} onClick={() => setEditing({ base: row })}>
                {t('banking.rules.newVersion')}
              </Button>
            ) : null}
          </span>
        ) : null,
    },
  ]

  return (
    <div className="grid gap-6">
      <PageHeader eyebrow={t('banking.workbench.eyebrow')} title={t('banking.moneyAccounts.title')} description={t('banking.moneyAccounts.summary')} />

      <section aria-labelledby="money-accounts-title" className="grid gap-2">
        <h2 id="money-accounts-title" className="text-sm font-semibold">
          {t('banking.accounts.title')}
        </h2>
        <DataTable
          label={t('banking.accounts.title')}
          columns={accountColumns}
          rows={accounts}
          getRowId={(row) => row.id ?? row.code ?? ''}
          rowTestId={(row) => `money-accounts-row-${row.code?.toLowerCase()}`}
          loading={accountsQ.isPending}
          error={accountsQ.error}
          onRetry={() => void accountsQ.refetch()}
          hasMore={accountsQ.hasNextPage}
          onLoadMore={() => void accountsQ.fetchNextPage()}
          loadingMore={accountsQ.isFetchingNextPage}
          totalCount={pagedTotal(accountsQ.data)}
          empty={{ title: t('banking.accounts.empty'), description: t('banking.accounts.emptyHint'), icon: Landmark }}
          data-testid="money-accounts-table"
        />
      </section>

      <section aria-labelledby="bank-rules-title" className="grid gap-2">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 id="bank-rules-title" className="text-sm font-semibold">
              {t('banking.rules.title')}
            </h2>
            <p className="text-[13px] text-ink-3">{t('banking.rules.summary')}</p>
          </div>
          {canManageRules ? (
            <Button type="button" variant="outline" data-testid="bank-rules-new" onClick={() => setEditing({})}>
              <FilePlus2 aria-hidden />
              {t('banking.rules.new')}
            </Button>
          ) : null}
        </div>
        <DataTable
          label={t('banking.rules.title')}
          columns={ruleColumns}
          rows={rules}
          getRowId={(row) => row.id ?? `${row.code}-${row.ruleVersion}`}
          rowTestId={(row) => `bank-rules-row-${row.id}`}
          loading={rulesQ.isPending}
          error={rulesQ.error}
          onRetry={() => void rulesQ.refetch()}
          hasMore={rulesQ.hasNextPage}
          onLoadMore={() => void rulesQ.fetchNextPage()}
          loadingMore={rulesQ.isFetchingNextPage}
          totalCount={pagedTotal(rulesQ.data)}
          empty={{ title: t('banking.rules.empty'), description: t('banking.rules.emptyHint') }}
          data-testid="bank-rules-table"
        />
      </section>

      {editing ? (
        <RuleDrawer
          base={editing.base}
          accounts={accounts}
          onClose={() => setEditing(null)}
          onSaved={() => {
            setEditing(null)
            void queryClient.invalidateQueries({ queryKey: bankingKeys.rules })
          }}
        />
      ) : null}

      {activating ? (
        <ConfirmDialog
          open
          onOpenChange={(next) => {
            if (!next) setActivating(null)
          }}
          title={t('banking.rules.activateTitle', { code: activating.code ?? '', version: activating.ruleVersion ?? 1 })}
          description={t('banking.rules.activateDetail')}
          confirmLabel={t('banking.rules.activate')}
          confirmTestId="bank-rules-activate-confirm"
          icon={Power}
          onConfirm={async () => {
            await bankingApi.activateRule(activating.id ?? '', activating.version ?? 0)
            toast.success(t('banking.rules.activated', { code: activating.code ?? '' }))
            setActivating(null)
            await queryClient.invalidateQueries({ queryKey: bankingKeys.all })
          }}
        />
      ) : null}
    </div>
  )
}

/** Creates a DRAFT rule version (a new code, or the next version of an ACTIVE rule's code). */
function RuleDrawer({ base, accounts, onClose, onSaved }: { base?: BankRuleDto; accounts: MoneyAccountDto[]; onClose: () => void; onSaved: () => void }) {
  const [code, setCode] = useState(base?.code ?? '')
  const [name, setName] = useState(base?.name ?? '')
  const [category, setCategory] = useState<BankCategory>(base?.category ?? 'BANK_CHARGES')
  const [direction, setDirection] = useState<RuleDirection>(base?.direction ?? 'OUT')
  const [tokens, setTokens] = useState((base?.narrationAny ?? []).join('\n'))
  const [referencePrefix, setReferencePrefix] = useState(base?.referencePrefix ?? '')
  const [transferPrefix, setTransferPrefix] = useState(base?.transferReferencePrefix ?? '')
  const [amountMin, setAmountMin] = useState(minorToInputString(base?.amountMinMinor, 'EGP'))
  const [amountMax, setAmountMax] = useState(minorToInputString(base?.amountMaxMinor, 'EGP'))
  const [priority, setPriority] = useState(String(base?.priority ?? 100))
  const [moneyAccountId, setMoneyAccountId] = useState(base?.moneyAccountId ?? '')
  const [problem, setProblem] = useState<unknown>(null)
  const formId = 'bank-rule-form'

  const save = useMutation({
    mutationFn: (request: CreateBankRuleRequest) => bankingApi.createRule(request),
    onSuccess: (rule) => {
      toast.success(t('banking.rules.saved', { code: rule.code ?? '', version: rule.ruleVersion ?? 1 }))
      onSaved()
    },
    onError: (error) => setProblem(error),
  })

  const submit = (event: FormEvent) => {
    event.preventDefault()
    const min = amountMin.trim() ? parseMoneyToMinor(amountMin, 'EGP') : undefined
    const max = amountMax.trim() ? parseMoneyToMinor(amountMax, 'EGP') : undefined
    if (min === null || max === null || !code.trim() || !name.trim()) {
      setProblem(new ProblemError({ status: 422, title: t('banking.rules.invalid'), detail: t('banking.rules.invalidDetail') }))
      return
    }
    save.mutate({
      code: code.trim().toUpperCase(),
      name: name.trim(),
      category,
      direction,
      narrationAny: tokens
        .split('\n')
        .map((token) => token.trim())
        .filter(Boolean),
      referencePrefix: referencePrefix.trim() || undefined,
      transferReferencePrefix: transferPrefix.trim() || undefined,
      amountMinMinor: min,
      amountMaxMinor: max,
      priority: Number.parseInt(priority, 10) || 100,
      moneyAccountId: moneyAccountId || undefined,
    })
  }

  return (
    <Drawer
      open
      onOpenChange={(next) => {
        if (!next) onClose()
      }}
      eyebrow={t('banking.rules.eyebrow')}
      title={base ? t('banking.rules.newVersionOf', { code: base.code ?? '' }) : t('banking.rules.new')}
      description={t('banking.rules.draftNote')}
      data-testid="bank-rules-drawer"
      footer={
        <Button type="submit" form={formId} disabled={save.isPending} data-testid="bank-rules-save">
          {save.isPending ? <Spinner /> : null}
          {t('banking.rules.saveDraft')}
        </Button>
      }
    >
      <form id={formId} className="grid gap-3" onSubmit={submit} noValidate>
        {problem ? <ProblemAlert error={problem} /> : null}
        <Field id="rule-code" label={t('banking.rules.code')}>
          <Input id="rule-code" value={code} readOnly={Boolean(base)} className="font-mono" onChange={(event) => setCode(event.target.value)} required />
        </Field>
        <Field id="rule-name" label={t('banking.rules.name')}>
          <Input id="rule-name" value={name} dir="auto" onChange={(event) => setName(event.target.value)} required />
        </Field>
        <div className="grid grid-cols-2 gap-3">
          <Field id="rule-category" label={t('banking.rules.category')}>
            <select id="rule-category" className={SELECT_CLASS} value={category} onChange={(event) => setCategory(event.target.value as BankCategory)}>
              {CATEGORIES.map((value) => (
                <option key={value} value={value}>
                  {categoryLabel(value)}
                </option>
              ))}
            </select>
          </Field>
          <Field id="rule-direction" label={t('banking.rules.directionLabel')}>
            <select id="rule-direction" className={SELECT_CLASS} value={direction} onChange={(event) => setDirection(event.target.value as RuleDirection)}>
              {DIRECTIONS.map((value) => (
                <option key={value} value={value}>
                  {t(`banking.rules.direction.${value}`)}
                </option>
              ))}
            </select>
          </Field>
        </div>
        <Field id="rule-tokens" label={t('banking.rules.tokens')} hint={t('banking.rules.tokensHint')}>
          <textarea
            id="rule-tokens"
            rows={3}
            dir="auto"
            className="w-full rounded-lg border border-input bg-transparent px-2 py-1.5 font-arabic text-sm outline-none focus-visible:border-ring focus-visible:ring-3 focus-visible:ring-ring/50"
            value={tokens}
            onChange={(event) => setTokens(event.target.value)}
          />
        </Field>
        <div className="grid grid-cols-2 gap-3">
          <Field id="rule-reference" label={t('banking.rules.referencePrefix')}>
            <Input id="rule-reference" value={referencePrefix} className="font-mono" onChange={(event) => setReferencePrefix(event.target.value)} />
          </Field>
          <Field id="rule-transfer" label={t('banking.rules.transferPrefix')}>
            <Input id="rule-transfer" value={transferPrefix} className="font-mono" onChange={(event) => setTransferPrefix(event.target.value)} />
          </Field>
          <Field id="rule-min" label={t('banking.rules.amountMin')}>
            <Input id="rule-min" inputMode="decimal" value={amountMin} onChange={(event) => setAmountMin(event.target.value)} />
          </Field>
          <Field id="rule-max" label={t('banking.rules.amountMax')}>
            <Input id="rule-max" inputMode="decimal" value={amountMax} onChange={(event) => setAmountMax(event.target.value)} />
          </Field>
          <Field id="rule-priority" label={t('banking.rules.priority')}>
            <Input id="rule-priority" inputMode="numeric" value={priority} onChange={(event) => setPriority(event.target.value)} />
          </Field>
          <Field id="rule-account" label={t('banking.rules.account')}>
            <select id="rule-account" className={SELECT_CLASS} value={moneyAccountId} onChange={(event) => setMoneyAccountId(event.target.value)}>
              <option value="">{t('banking.rules.anyAccount')}</option>
              {accounts.map((account) => (
                <option key={account.id} value={account.id}>
                  {account.code}
                </option>
              ))}
            </select>
          </Field>
        </div>
      </form>
    </Drawer>
  )
}

function Field({ id, label, hint, children }: { id: string; label: string; hint?: string; children: ReactNode }) {
  return (
    <div className="grid gap-1.5">
      <Label htmlFor={id}>{label}</Label>
      {children}
      {hint ? <p className="text-xs text-ink-3">{hint}</p> : null}
    </div>
  )
}
