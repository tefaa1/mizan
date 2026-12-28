import { useInfiniteQuery, useQuery, useQueryClient } from '@tanstack/react-query'
import { FilePlus2, Truck } from 'lucide-react'
import { type FormEvent, type ReactNode, useState } from 'react'
import { useSearchParams } from 'react-router'
import { toast } from 'sonner'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { CodeId } from '@/components/kit/CodeId'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { Drawer } from '@/components/kit/Drawer'
import { KeyValue, type KeyValueItem } from '@/components/kit/KeyValue'
import { Money } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { StatusChip } from '@/components/kit/StatusChip'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { Spinner } from '@/components/ui/spinner'
import { Textarea } from '@/components/ui/textarea'
import { useSession } from '@/features/auth/session'
import { useDemoClock } from '@/features/demo/hooks'
import { formatBasisPoints, t, tOr } from '@/i18n'
import { ProblemError } from '@/lib/api'
import { minorToInputString, parseMoneyToMinor } from '@/lib/money'
import { flattenPages, pagedTotal } from '@/lib/query'
import { cn } from '@/lib/utils'
import { type ContractTerms, contractQuery, type LiabilityRule, type ProviderContractResponse, type ProviderSummary, providersApi, providersKeys, providersQuery } from './api'
import { bandLabel, changedTerms, liabilityTypes, rateGrid, rateSheets, testIdQualifier, withRate } from './contract-model'

const SELECT_CLASS =
  'h-8 rounded-lg border border-input bg-transparent px-2 text-sm outline-none focus-visible:border-ring focus-visible:ring-3 focus-visible:ring-ring/50'

const LIABILITY_RULES: LiabilityRule['rule'][] = ['FULL_EXPOSURE', 'DECLARED_VALUE_CAPPED', 'FLAT_CAP_BY_WEIGHT', 'VALUE_PLUS_SHIPPING']

const label = (prefix: string, code: string | undefined) => (code ? tOr(`providers.${prefix}.${code}`, code) : '')

/**
 * Screen 10 (PRODUCT 10.4): providers (couriers and the aggregator with its carriers) and their effective-dated
 * contracts: the rate card as a zone x weight-band grid, COD fee, return and refusal fees, VAT, rounding, tolerance,
 * remittance lag, claim windows and liability rules per exception type, and response time. An edit is a new version.
 */
export function ProvidersPage() {
  const [params, setParams] = useSearchParams()
  const providersQ = useInfiniteQuery(providersQuery())
  const providers = flattenPages(providersQ.data)
  const selectedId = params.get('provider') ?? ''
  const selected = providers.find((provider) => provider.id === selectedId)

  const select = (provider: ProviderSummary) => {
    const next = new URLSearchParams(params)
    next.set('provider', provider.id ?? '')
    next.delete('version')
    setParams(next)
  }

  const columns: DataTableColumn<ProviderSummary>[] = [
    { id: 'code', header: t('providers.list.code'), width: 110, cell: (row) => <CodeId value={row.code ?? ''} /> },
    {
      id: 'name',
      header: t('providers.list.name'),
      cell: (row) => (
        <span className="grid">
          <BidiText className="truncate">{row.nameEn ?? ''}</BidiText>
          {row.nameAr ? (
            <span lang="ar" dir="auto" className="truncate font-arabic text-xs text-ink-3">
              {row.nameAr}
            </span>
          ) : null}
        </span>
      ),
    },
    { id: 'kind', header: t('providers.list.kind'), width: 120, cell: (row) => label('kind', row.kind) },
    { id: 'carriers', header: t('providers.list.carriers'), width: 140, cell: (row) => (row.carriers ?? []).join(', ') },
    {
      id: 'contract',
      header: t('providers.list.contract'),
      width: 190,
      cell: (row) =>
        row.currentContract ? (
          <span>
            {t('providers.versionShort', { version: row.currentContract.version ?? 1 })} · {t('providers.from')}{' '}
            <BusinessDate value={row.currentContract.effectiveFrom ?? ''} format="short" />
          </span>
        ) : (
          <span className="text-ink-3">{t('providers.list.noContract')}</span>
        ),
    },
    {
      id: 'next',
      header: t('providers.list.next'),
      width: 150,
      cell: (row) =>
        row.nextContract ? (
          <StatusChip tone="info" label={t('providers.list.nextFrom', { version: row.nextContract.version ?? 0, date: row.nextContract.effectiveFrom ?? '' })} state="SCHEDULED" />
        ) : null,
    },
    { id: 'payout', header: t('providers.list.payout'), width: 140, cell: (row) => label('cadence', row.currentContract?.payoutCadence) },
    {
      id: 'lag',
      header: t('providers.list.lag'),
      width: 130,
      numeric: true,
      cell: (row) => (row.lag ? t('providers.lagValue', { expected: row.lag.expectedBd, grace: row.lag.graceBd }) : ''),
    },
  ]

  return (
    <div className="grid gap-5">
      <PageHeader eyebrow={t('providers.eyebrow')} title={t('providers.providers.title')} description={t('providers.providers.summary')} />
      <DataTable
        label={t('providers.list.label')}
        columns={columns}
        rows={providers}
        getRowId={(row) => row.id ?? row.code ?? ''}
        rowTestId={(row) => `providers-row-${testIdQualifier(row.code ?? '')}`}
        selectedRowId={selectedId || null}
        onRowActivate={select}
        loading={providersQ.isPending}
        error={providersQ.error}
        onRetry={() => void providersQ.refetch()}
        hasMore={providersQ.hasNextPage}
        onLoadMore={() => void providersQ.fetchNextPage()}
        loadingMore={providersQ.isFetchingNextPage}
        totalCount={pagedTotal(providersQ.data)}
        empty={{ title: t('providers.list.empty'), description: t('providers.list.emptyHint'), icon: Truck }}
        data-testid="providers-table"
      />
      {selectedId ? <ContractPanel key={selectedId} providerId={selectedId} provider={selected} /> : <p className="text-[13px] text-ink-3">{t('providers.pickHint')}</p>}
    </div>
  )
}

function ContractPanel({ providerId, provider }: { providerId: string; provider: ProviderSummary | undefined }) {
  const session = useSession()
  const [params, setParams] = useSearchParams()
  const versionParam = params.get('version')
  const version = versionParam && /^\d+$/.test(versionParam) ? Number(versionParam) : null
  const contractQ = useQuery(contractQuery(providerId, version))
  const contract = contractQ.data
  const [editing, setEditing] = useState(false)
  const canManage = session.can('contracts:manage')

  const chooseVersion = (next: number | null) => {
    const copy = new URLSearchParams(params)
    if (next === null) copy.delete('version')
    else copy.set('version', String(next))
    setParams(copy, { replace: true })
  }

  if (contractQ.error) return <ProblemAlert error={contractQ.error} onRetry={() => void contractQ.refetch()} />
  if (!contract) {
    return (
      <p className="flex items-center gap-2 text-[13px] text-ink-3">
        <Spinner /> {t('providers.loadingContract')}
      </p>
    )
  }
  const terms = contract.terms

  return (
    <section className="grid gap-4" aria-labelledby="providers-contract-title" data-testid="providers-contract" data-version={contract.version}>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 id="providers-contract-title" className="text-base font-semibold">
            {t('providers.contract.title', { provider: provider?.nameEn ?? contract.providerCode ?? '' })}
          </h2>
          <p className="text-[13px] text-ink-3">
            {t('providers.contract.versionLine', { version: contract.version ?? 1 })} · {t('providers.from')} <BusinessDate value={contract.effectiveFrom ?? ''} />
            {contract.effectiveTo ? (
              <>
                {' '}
                {t('providers.to')} <BusinessDate value={contract.effectiveTo} />
              </>
            ) : null}
          </p>
        </div>
        {canManage ? (
          <Button type="button" data-testid="providers-new-version" onClick={() => setEditing(true)}>
            <FilePlus2 aria-hidden />
            {t('providers.edit.newVersion')}
          </Button>
        ) : null}
      </div>

      {(contract.versions ?? []).length > 0 ? (
        <nav aria-label={t('providers.contract.versions')} className="flex flex-wrap gap-1.5" data-testid="providers-versions">
          {(contract.versions ?? []).map((ref) => {
            const current = ref.version === contract.version
            return (
              <button
                key={ref.version}
                type="button"
                aria-current={current || undefined}
                data-testid={`providers-version-${ref.version}`}
                onClick={() => chooseVersion(ref.inForce ? null : (ref.version ?? null))}
                className={cn(
                  'rounded-md border px-2 py-1 text-xs outline-none focus-visible:ring-2 focus-visible:ring-ring/40',
                  current ? 'border-money bg-money-subtle text-ink' : 'border-line bg-surface text-ink-2 hover:bg-hover',
                )}
              >
                {t('providers.versionShort', { version: ref.version ?? 0 })} · <BusinessDate value={ref.effectiveFrom ?? ''} format="short" />
                {ref.inForce ? <span className="ms-1 text-money">({t('providers.contract.inForce')})</span> : null}
              </button>
            )
          })}
        </nav>
      ) : null}

      <TermsView terms={terms} />

      {editing ? <ContractEditor providerId={providerId} contract={contract} onClose={() => setEditing(false)} onSaved={(saved) => chooseVersion(saved)} /> : null}
    </section>
  )
}

function TermsView({ terms }: { terms: ContractTerms }) {
  const currency = terms.currency
  const money = (minor: number | undefined) => (minor === undefined ? '' : <Money minor={minor} currency={currency} />)
  const items: KeyValueItem[] = [
    {
      label: t('providers.terms.codFee'),
      value: t('providers.terms.codFeeValue', {
        rate: formatBasisPoints(terms.codFee.rateBp),
        min: minorToInputString(terms.codFee.minMinor, currency),
        max: minorToInputString(terms.codFee.maxMinor, currency),
      }),
    },
    { label: t('providers.terms.returnFee'), value: money(terms.returnFeeMinor) },
    { label: t('providers.terms.refusalMerchant'), value: money(terms.refusalFee.merchantMinor) },
    { label: t('providers.terms.refusalCustomer'), value: money(terms.refusalFee.customerMinor) },
    { label: t('providers.terms.extraKg'), value: money(terms.extraKgMinor) },
    { label: t('providers.terms.vat'), value: formatBasisPoints(terms.vatRateBp) },
    { label: t('providers.terms.rounding'), value: t('providers.terms.roundingValue', { mode: label('rounding', terms.rounding.mode), level: label('level', terms.rounding.level) }) },
    {
      label: t('providers.terms.tolerance'),
      value: terms.tolerance.bp ? t('providers.terms.toleranceBoth', { amount: minorToInputString(terms.tolerance.minor, currency), bp: formatBasisPoints(terms.tolerance.bp) }) : money(terms.tolerance.minor),
    },
    { label: t('providers.terms.lag'), value: t('providers.lagValue', { expected: terms.lag.expectedBd, grace: terms.lag.graceBd }) },
    { label: t('providers.terms.payout'), value: t('providers.terms.payoutValue', { cadence: label('cadence', terms.payout.cadence), minimum: minorToInputString(terms.payout.minimumMinor, currency) }) },
    { label: t('providers.terms.responseTime'), value: t('providers.days', { count: terms.responseTimeBd }) },
    { label: t('providers.terms.currency'), value: currency },
  ]
  if (terms.aggregatorFeeMinor !== undefined) items.push({ label: t('providers.terms.aggregatorFee'), value: money(terms.aggregatorFeeMinor) })
  if (terms.carriers?.length) items.push({ label: t('providers.terms.carriers'), value: terms.carriers.join(', ') })

  const sheets = rateSheets(terms)
  const windows = Object.entries(terms.claimWindowsBd ?? {}).sort(([a], [b]) => a.localeCompare(b))

  return (
    <div className="grid gap-4">
      <section className="panel p-3" aria-labelledby="providers-terms-title" data-testid="providers-terms">
        <h3 id="providers-terms-title" className="mb-2 text-sm font-semibold">
          {t('providers.terms.title')}
        </h3>
        <KeyValue columns={3} items={items} />
      </section>

      <section className="grid gap-3" aria-labelledby="providers-rates-title">
        <h3 id="providers-rates-title" className="text-sm font-semibold">
          {t('providers.rates.title')}
        </h3>
        {sheets.length === 0 ? <p className="text-[13px] text-ink-3">{t('providers.rates.none')}</p> : null}
        {sheets.map((sheet) => (
          <RateTable key={`${sheet.feeType}-${sheet.service}`} terms={terms} feeType={sheet.feeType} service={sheet.service} />
        ))}
      </section>

      <div className="grid gap-4 lg:grid-cols-2">
        <section className="panel p-3" aria-labelledby="providers-windows-title">
          <h3 id="providers-windows-title" className="mb-2 text-sm font-semibold">
            {t('providers.windows.title')}
          </h3>
          <table className="w-full text-[13px]" data-testid="providers-claim-windows">
            <thead>
              <tr className="text-xs text-ink-3">
                <th scope="col" className="py-1 text-start font-medium">
                  {t('providers.windows.type')}
                </th>
                <th scope="col" className="py-1 text-end font-medium">
                  {t('providers.windows.days')}
                </th>
              </tr>
            </thead>
            <tbody>
              {windows.map(([type, days]) => (
                <tr key={type} className="border-t border-line">
                  <th scope="row" className="py-1 text-start font-normal">
                    {label('exceptionType', type)}
                  </th>
                  <td className="py-1 text-end tabular-nums" data-testid={`providers-window-${testIdQualifier(type)}`}>
                    {t('providers.days', { count: days })}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </section>

        <section className="panel p-3" aria-labelledby="providers-liability-title">
          <h3 id="providers-liability-title" className="mb-2 text-sm font-semibold">
            {t('providers.liability.title')}
          </h3>
          <table className="w-full text-[13px]" data-testid="providers-liability">
            <thead>
              <tr className="text-xs text-ink-3">
                <th scope="col" className="py-1 text-start font-medium">
                  {t('providers.windows.type')}
                </th>
                <th scope="col" className="py-1 text-start font-medium">
                  {t('providers.liability.rule')}
                </th>
                <th scope="col" className="py-1 text-end font-medium">
                  {t('providers.liability.cap')}
                </th>
              </tr>
            </thead>
            <tbody>
              {liabilityTypes(terms).map((type) => {
                const rule = terms.liability[type]
                return (
                  <tr key={type} className="border-t border-line" data-testid={`providers-liability-${testIdQualifier(type)}`}>
                    <th scope="row" className="py-1 text-start font-normal">
                      {type === 'DEFAULT' ? t('providers.liability.default') : label('exceptionType', type)}
                    </th>
                    <td className="py-1">{label('liabilityRule', rule.rule)}</td>
                    <td className="py-1 text-end">
                      {rule.capMinor !== undefined ? <Money minor={rule.capMinor} currency={terms.currency} /> : null}
                      {(rule.weightCaps ?? []).map((cap) => (
                        <span key={cap.maxGrams} className="block text-xs text-ink-3">
                          {bandLabel(cap.maxGrams)}: {minorToInputString(cap.capMinor, terms.currency)}
                        </span>
                      ))}
                    </td>
                  </tr>
                )
              })}
            </tbody>
          </table>
        </section>
      </div>
    </div>
  )
}

function RateTable({ terms, feeType, service }: { terms: ContractTerms; feeType: ContractTerms['rateCard'][number]['feeType']; service: string }) {
  const grid = rateGrid(terms, feeType, service)
  return (
    <div className="panel overflow-x-auto p-3">
      <table className="w-full min-w-[28rem] text-[13px]" data-testid={`providers-rate-card-${testIdQualifier(`${feeType}-${service}`)}`}>
        <caption className="mb-2 text-start text-xs text-ink-3">{t('providers.rates.caption', { fee: label('feeType', feeType), service, currency: terms.currency })}</caption>
        <thead>
          <tr className="text-xs text-ink-3">
            <th scope="col" className="py-1 text-start font-medium">
              {t('providers.rates.zone')}
            </th>
            {grid.bands.map((band) => (
              <th key={band} scope="col" className="py-1 text-end font-medium">
                {bandLabel(band)}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {grid.zones.map((zone) => (
            <tr key={zone} className="border-t border-line">
              <th scope="row" className="py-1 text-start font-normal">
                <span>{zone}</span>
                {terms.zones?.[zone]?.length ? <span className="block truncate text-xs text-ink-3">{terms.zones[zone].join(', ')}</span> : null}
              </th>
              {grid.bands.map((band) => {
                const amount = grid.cell(zone, band)
                return (
                  <td key={band} className="py-1 text-end" data-testid={`providers-rate-${testIdQualifier(`${feeType}-${zone}-${band}`)}`}>
                    {amount === undefined ? <span className="text-ink-3">–</span> : <Money minor={amount} currency={terms.currency} showCurrency={false} />}
                  </td>
                )
              })}
            </tr>
          ))}
        </tbody>
      </table>
      {feeType === 'DELIVERY' && terms.extraKgMinor ? (
        <p className="mt-1 text-xs text-ink-3">{t('providers.rates.extraKg', { amount: minorToInputString(terms.extraKgMinor, terms.currency) })}</p>
      ) : null}
    </div>
  )
}

// ------------------------------------------------------------------------------------------------------ editor

/** A money input over minor units: keeps the typed text, reports the parsed amount (null when invalid). */
function MoneyInput({ id, minor, currency, onChange, testId, label: aria }: { id?: string; minor: number | undefined; currency: string; onChange: (minor: number | null) => void; testId?: string; label?: string }) {
  const [text, setText] = useState(minorToInputString(minor, currency))
  const invalid = text.trim() !== '' && parseMoneyToMinor(text, currency) === null
  return (
    <Input
      id={id}
      inputMode="decimal"
      className="h-7 text-end tabular-nums"
      value={text}
      aria-label={aria}
      aria-invalid={invalid || undefined}
      data-testid={testId}
      onChange={(event) => {
        setText(event.target.value)
        onChange(event.target.value.trim() ? parseMoneyToMinor(event.target.value, currency) : null)
      }}
    />
  )
}

function IntInput({ id, value, onChange, testId, label: aria }: { id?: string; value: number | undefined; onChange: (value: number | null) => void; testId?: string; label?: string }) {
  const [text, setText] = useState(value === undefined ? '' : String(value))
  return (
    <Input
      id={id}
      inputMode="numeric"
      className="h-7 text-end tabular-nums"
      value={text}
      aria-label={aria}
      aria-invalid={(text.trim() !== '' && !/^\d+$/.test(text.trim())) || undefined}
      data-testid={testId}
      onChange={(event) => {
        setText(event.target.value)
        onChange(/^\d+$/.test(event.target.value.trim()) ? Number(event.target.value.trim()) : null)
      }}
    />
  )
}

/**
 * A new contract version: the terms of the shown version as a starting point, an effective date on or after today
 * and a reason. Sent with If-Match on the latest version (412 when someone else saved first).
 */
function ContractEditor({ providerId, contract, onClose, onSaved }: { providerId: string; contract: ProviderContractResponse; onClose: () => void; onSaved: (version: number | null) => void }) {
  const queryClient = useQueryClient()
  const clock = useDemoClock()
  const today = clock.data?.asOfDate ?? ''
  const [terms, setTerms] = useState<ContractTerms>(() => structuredClone(contract.terms))
  const [invalid, setInvalid] = useState<Set<string>>(new Set())
  const [effectiveFrom, setEffectiveFrom] = useState('')
  const [reason, setReason] = useState('')
  const [problem, setProblem] = useState<unknown>(null)
  const [saving, setSaving] = useState(false)
  const currency = terms.currency
  const changes = changedTerms(contract.terms, terms)

  const mark = (key: string, value: number | null, apply: (value: number) => void) => {
    setInvalid((current) => {
      const next = new Set(current)
      if (value === null) next.add(key)
      else next.delete(key)
      return next
    })
    if (value !== null) apply(value)
  }
  const update = (change: (draft: ContractTerms) => void) =>
    setTerms((current) => {
      const draft = structuredClone(current)
      change(draft)
      return draft
    })

  const submit = async (event: FormEvent) => {
    event.preventDefault()
    if (invalid.size > 0 || !effectiveFrom || !reason.trim()) {
      setProblem(new ProblemError({ status: 422, title: t('providers.edit.invalid'), detail: t('providers.edit.invalidDetail') }))
      return
    }
    setSaving(true)
    setProblem(null)
    try {
      const saved = await providersApi.createVersion(providerId, contract.latestVersion ?? contract.version ?? 0, {
        kind: contract.kind ?? 'COURIER',
        effectiveFrom,
        reason: reason.trim(),
        calendarId: contract.calendarId,
        terms,
      })
      toast.success(t('providers.edit.saved', { version: saved.version ?? 0 }))
      await queryClient.invalidateQueries({ queryKey: providersKeys.all })
      onSaved(saved.version ?? null)
      onClose()
    } catch (error) {
      setProblem(error)
    } finally {
      setSaving(false)
    }
  }

  const sheets = rateSheets(terms)
  const formId = 'providers-contract-form'

  return (
    <Drawer
      open
      size="lg"
      onOpenChange={(next) => {
        if (!next) onClose()
      }}
      eyebrow={t('providers.edit.eyebrow', { code: contract.providerCode ?? '' })}
      title={t('providers.edit.title', { version: (contract.latestVersion ?? contract.version ?? 0) + 1 })}
      description={t('providers.edit.description')}
      data-testid="providers-editor"
      footer={
        <>
          <span className="me-auto text-xs text-ink-3" role="status" data-testid="providers-changes">
            {t('providers.edit.changes', { count: changes.length })}
          </span>
          <Button type="submit" form={formId} disabled={saving || changes.length === 0} data-testid="providers-save">
            {saving ? <Spinner /> : null}
            {t('providers.edit.save')}
          </Button>
        </>
      }
    >
      <form id={formId} className="grid gap-4" onSubmit={submit} noValidate>
        {problem ? <ProblemAlert error={problem} /> : null}
        <div className="grid grid-cols-2 gap-3">
          <div className="grid gap-1.5">
            <Label htmlFor="contract-effective">{t('providers.edit.effectiveFrom')}</Label>
            <Input id="contract-effective" type="date" min={today || undefined} value={effectiveFrom} required data-testid="providers-effective-from" onChange={(event) => setEffectiveFrom(event.target.value)} />
            <p className="text-xs text-ink-3">{t('providers.edit.effectiveHint')}</p>
          </div>
          <div className="grid gap-1.5">
            <Label htmlFor="contract-reason">{t('providers.edit.reason')}</Label>
            <Textarea id="contract-reason" rows={2} dir="auto" value={reason} required data-testid="providers-reason" onChange={(event) => setReason(event.target.value)} />
          </div>
        </div>

        <fieldset className="grid gap-2">
          <legend className="mb-1 text-sm font-semibold">{t('providers.terms.title')}</legend>
          <div className="grid grid-cols-3 gap-3">
            <EditField id="codfee-rate" label={t('providers.edit.codFeeRate')}>
              <IntInput id="codfee-rate" value={terms.codFee.rateBp} onChange={(value) => mark('codFee.rateBp', value, (v) => update((d) => void (d.codFee.rateBp = v)))} />
            </EditField>
            <EditField id="codfee-min" label={t('providers.edit.codFeeMin')}>
              <MoneyInput id="codfee-min" minor={terms.codFee.minMinor} currency={currency} onChange={(value) => mark('codFee.minMinor', value, (v) => update((d) => void (d.codFee.minMinor = v)))} />
            </EditField>
            <EditField id="codfee-max" label={t('providers.edit.codFeeMax')}>
              <MoneyInput id="codfee-max" minor={terms.codFee.maxMinor} currency={currency} onChange={(value) => mark('codFee.maxMinor', value, (v) => update((d) => void (d.codFee.maxMinor = v)))} />
            </EditField>
            <EditField id="return-fee" label={t('providers.terms.returnFee')}>
              <MoneyInput id="return-fee" minor={terms.returnFeeMinor} currency={currency} onChange={(value) => mark('returnFeeMinor', value, (v) => update((d) => void (d.returnFeeMinor = v)))} />
            </EditField>
            <EditField id="refusal-merchant" label={t('providers.terms.refusalMerchant')}>
              <MoneyInput id="refusal-merchant" minor={terms.refusalFee.merchantMinor} currency={currency} onChange={(value) => mark('refusal.merchant', value, (v) => update((d) => void (d.refusalFee.merchantMinor = v)))} />
            </EditField>
            <EditField id="refusal-customer" label={t('providers.terms.refusalCustomer')}>
              <MoneyInput id="refusal-customer" minor={terms.refusalFee.customerMinor} currency={currency} onChange={(value) => mark('refusal.customer', value, (v) => update((d) => void (d.refusalFee.customerMinor = v)))} />
            </EditField>
            <EditField id="vat-bp" label={t('providers.edit.vatBp')}>
              <IntInput id="vat-bp" value={terms.vatRateBp} onChange={(value) => mark('vatRateBp', value, (v) => update((d) => void (d.vatRateBp = v)))} />
            </EditField>
            <EditField id="tolerance" label={t('providers.terms.tolerance')}>
              <MoneyInput id="tolerance" minor={terms.tolerance.minor} currency={currency} onChange={(value) => mark('tolerance.minor', value, (v) => update((d) => void (d.tolerance.minor = v)))} />
            </EditField>
            <EditField id="rounding" label={t('providers.terms.rounding')}>
              <select id="rounding" className={SELECT_CLASS} value={terms.rounding.mode} onChange={(event) => update((d) => void (d.rounding.mode = event.target.value as ContractTerms['rounding']['mode']))}>
                {(['HALF_UP', 'HALF_EVEN', 'DOWN', 'UP'] as const).map((mode) => (
                  <option key={mode} value={mode}>
                    {label('rounding', mode)}
                  </option>
                ))}
              </select>
            </EditField>
            <EditField id="lag-expected" label={t('providers.edit.lagExpected')}>
              <IntInput id="lag-expected" value={terms.lag.expectedBd} onChange={(value) => mark('lag.expectedBd', value, (v) => update((d) => void (d.lag.expectedBd = v)))} />
            </EditField>
            <EditField id="lag-grace" label={t('providers.edit.lagGrace')}>
              <IntInput id="lag-grace" value={terms.lag.graceBd} onChange={(value) => mark('lag.graceBd', value, (v) => update((d) => void (d.lag.graceBd = v)))} />
            </EditField>
            <EditField id="response-time" label={t('providers.terms.responseTime')}>
              <IntInput id="response-time" value={terms.responseTimeBd} onChange={(value) => mark('responseTimeBd', value, (v) => update((d) => void (d.responseTimeBd = v)))} />
            </EditField>
          </div>
        </fieldset>

        {sheets.map((sheet) => {
          const grid = rateGrid(terms, sheet.feeType, sheet.service)
          return (
            <fieldset key={`${sheet.feeType}-${sheet.service}`} className="grid gap-2">
              <legend className="mb-1 text-sm font-semibold">{t('providers.rates.caption', { fee: label('feeType', sheet.feeType), service: sheet.service, currency })}</legend>
              <table className="w-full text-[13px]">
                <thead>
                  <tr className="text-xs text-ink-3">
                    <th scope="col" className="text-start font-medium">
                      {t('providers.rates.zone')}
                    </th>
                    {grid.bands.map((band) => (
                      <th key={band} scope="col" className="text-end font-medium">
                        {bandLabel(band)}
                      </th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {grid.zones.map((zone) => (
                    <tr key={zone}>
                      <th scope="row" className="pe-2 text-start font-normal">
                        {zone}
                      </th>
                      {grid.bands.map((band) => {
                        const amount = grid.cell(zone, band)
                        const key = `${sheet.feeType}|${sheet.service}|${zone}|${band}`
                        return (
                          <td key={band} className="p-0.5">
                            {amount === undefined ? null : (
                              <MoneyInput
                                minor={amount}
                                currency={currency}
                                label={t('providers.edit.rateCell', { zone, band: bandLabel(band) })}
                                testId={`providers-edit-rate-${testIdQualifier(`${sheet.feeType}-${zone}-${band}`)}`}
                                onChange={(value) =>
                                  mark(key, value, (v) =>
                                    update((d) => void (d.rateCard = withRate(d.rateCard, { zone, maxGrams: band, feeType: sheet.feeType, service: sheet.service }, v))),
                                  )
                                }
                              />
                            )}
                          </td>
                        )
                      })}
                    </tr>
                  ))}
                </tbody>
              </table>
            </fieldset>
          )
        })}

        <fieldset className="grid gap-2">
          <legend className="mb-1 text-sm font-semibold">{t('providers.windows.title')}</legend>
          <div className="grid grid-cols-3 gap-3">
            {Object.keys(terms.claimWindowsBd ?? {})
              .sort()
              .map((type) => (
                <EditField key={type} id={`window-${type}`} label={label('exceptionType', type)}>
                  <IntInput id={`window-${type}`} value={terms.claimWindowsBd[type]} onChange={(value) => mark(`window.${type}`, value, (v) => update((d) => void (d.claimWindowsBd[type] = v)))} />
                </EditField>
              ))}
          </div>
        </fieldset>

        <fieldset className="grid gap-2">
          <legend className="mb-1 text-sm font-semibold">{t('providers.liability.title')}</legend>
          {liabilityTypes(terms).map((type) => {
            const rule = terms.liability[type]
            return (
              <div key={type} className="grid grid-cols-[minmax(0,1fr)_14rem_9rem] items-center gap-2">
                <span className="text-[13px]">{type === 'DEFAULT' ? t('providers.liability.default') : label('exceptionType', type)}</span>
                <select
                  aria-label={t('providers.edit.ruleFor', { type })}
                  className={SELECT_CLASS}
                  value={rule.rule}
                  onChange={(event) => update((d) => void (d.liability[type] = { ...d.liability[type], rule: event.target.value as LiabilityRule['rule'] }))}
                >
                  {LIABILITY_RULES.map((value) => (
                    <option key={value} value={value}>
                      {label('liabilityRule', value)}
                    </option>
                  ))}
                </select>
                {rule.rule === 'DECLARED_VALUE_CAPPED' ? (
                  <MoneyInput
                    minor={rule.capMinor}
                    currency={currency}
                    label={t('providers.edit.capFor', { type })}
                    onChange={(value) => mark(`cap.${type}`, value, (v) => update((d) => void (d.liability[type] = { ...d.liability[type], capMinor: v })))}
                  />
                ) : (
                  <span />
                )}
              </div>
            )
          })}
        </fieldset>
      </form>
    </Drawer>
  )
}

function EditField({ id, label: text, children }: { id: string; label: string; children: ReactNode }) {
  return (
    <div className="grid gap-1">
      <Label htmlFor={id} className="text-xs text-ink-2">
        {text}
      </Label>
      {children}
    </div>
  )
}
