import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { FileCog, Lock } from 'lucide-react'
import { useState } from 'react'
import { useNavigate, useSearchParams } from 'react-router'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { CodeId } from '@/components/kit/CodeId'
import { EmptyState } from '@/components/kit/EmptyState'
import { KeyValue } from '@/components/kit/KeyValue'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { defineStatuses, statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Skeleton } from '@/components/ui/skeleton'
import { useSession } from '@/features/auth/session'
import {
  accountText,
  amountText,
  conditionText,
  defaultRuleset,
  definitionRules,
  keyText,
  postingRuleKeys,
  type RulesetDetail as RulesetDetailDto,
  type LineTemplate,
  type RuleDefinition,
  type Ruleset,
  type RulesetSummary,
  rulesetQuery,
  rulesetsQuery,
  type RuleSummary,
  versionsOf,
} from '@/features/postingrules/api'
import { t, tOr } from '@/i18n'
import { api, newIdempotencyKey } from '@/lib/api'
import { flattenPages } from '@/lib/query'
import { cn } from '@/lib/utils'

const RULESET_STATUS = defineStatuses({
  ACTIVE: { tone: 'positive', label: 'postingrules.state.ACTIVE' },
  SUPERSEDED: { tone: 'neutral', label: 'postingrules.state.SUPERSEDED' },
  DRAFT: { tone: 'neutral', label: 'postingrules.state.DRAFT' },
  SIMULATED: { tone: 'progress', label: 'postingrules.state.SIMULATED' },
  PROPOSED: { tone: 'progress', label: 'postingrules.state.PROPOSED' },
  REJECTED: { tone: 'negative', label: 'postingrules.state.REJECTED' },
})

function effectiveText(ruleset: RulesetSummary): string {
  if (!ruleset.effectiveFrom) return '—'
  return ruleset.effectiveTo
    ? t('postingrules.effectiveRange', { from: ruleset.effectiveFrom, to: ruleset.effectiveTo })
    : t('postingrules.effectiveOpen', { from: ruleset.effectiveFrom })
}

/**
 * Screen 21: read-only viewer of the entity's posting rulesets (ADR-004): the list with state, version and effective
 * dates on the start side, the chosen ruleset's rules (event, condition, line templates) on the end side.
 */
/** r2b P1: a new DRAFT from the chosen version; DRAFT and SIMULATED versions open in the editor. */
function EditorActions({ ruleset }: { ruleset: RulesetSummary }) {
  const { can } = useSession()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const [key] = useState(newIdempotencyKey)
  const create = useMutation({
    mutationFn: () => api.post<RulesetDetailDto>('/api/posting-rulesets', { basedOnId: ruleset.id }, { idempotencyKey: key }),
    meta: { silentError: true },
    onSuccess: (detail) => {
      void queryClient.invalidateQueries({ queryKey: postingRuleKeys.all })
      if (detail.id) void navigate(`/app/posting-rules/${detail.id}/edit`)
    },
  })
  if (!can('rules:author') || ruleset.purpose === 'OPENING') return null
  if (ruleset.state === 'DRAFT' || ruleset.state === 'SIMULATED') {
    return (
      <Button variant="outline" onClick={() => void navigate(`/app/posting-rules/${ruleset.id}/edit`)} data-testid="rules-edit">
        {t('postingrules.edit.open')}
      </Button>
    )
  }
  return (
    <>
      {create.error ? <ProblemAlert error={create.error} /> : null}
      <Button onClick={() => create.mutate()} disabled={create.isPending} data-testid="rules-new-draft">
        {t('postingrules.edit.newDraft')}
      </Button>
    </>
  )
}

export function PostingRulesPage() {
  const [params, setParams] = useSearchParams()
  const rulesets = useInfiniteQuery(rulesetsQuery)
  const all = flattenPages(rulesets.data)
  const selected = defaultRuleset(all, params.get('ruleset'))

  const select = (id: string | undefined) =>
    id &&
    setParams(
      (current) => {
        const next = new URLSearchParams(current)
        next.set('ruleset', id)
        return next
      },
      { replace: true },
    )

  return (
    <div>
      <PageHeader
        eyebrow={t('postingrules.eyebrow')}
        title={t('postingrules.title')}
        description={t('postingrules.summary')}
        meta={<StatusChip tone="neutral" icon={Lock} label={t('postingrules.readOnly')} />}
        actions={selected ? <EditorActions ruleset={selected} /> : null}
      />
      {rulesets.isPending ? (
        <Skeleton className="h-64 w-full" />
      ) : rulesets.error ? (
        <ProblemAlert error={rulesets.error} onRetry={() => void rulesets.refetch()} />
      ) : all.length === 0 ? (
        <EmptyState icon={FileCog} title={t('postingrules.empty.title')} description={t('postingrules.empty.description')} />
      ) : (
        <div className="grid gap-4 lg:grid-cols-[18rem_minmax(0,1fr)]">
          <nav aria-label={t('postingrules.rulesetsLabel')} className="panel self-start p-2">
            <h2 className="eyebrow px-2 pt-1 pb-2">{t('postingrules.rulesets')}</h2>
            <ul className="space-y-1" data-testid="postingrules-rulesets">
              {all.map((ruleset) => {
                const current = ruleset.id === selected?.id
                return (
                  <li key={ruleset.id}>
                    <button
                      type="button"
                      aria-current={current ? 'true' : undefined}
                      onClick={() => select(ruleset.id)}
                      className={cn('w-full rounded-md px-2 py-1.5 text-start hover:bg-hover', current && 'bg-money-subtle')}
                      data-testid={`postingrules-ruleset-${ruleset.code}-v${ruleset.versionNo}`}
                    >
                      <span className="flex items-center justify-between gap-2">
                        <span className="code-id text-[13px] font-medium">{ruleset.code}</span>
                        <StatusChip {...statusChipProps(RULESET_STATUS, ruleset.state)} />
                      </span>
                      <span className="mt-0.5 block text-xs text-ink-3">
                        {t('postingrules.version', { version: ruleset.versionNo ?? 1 })} · {tOr(`postingrules.purpose.${ruleset.purpose}`, ruleset.purpose ?? '')} ·{' '}
                        {t('postingrules.ruleCount', { count: ruleset.ruleCount ?? 0 })}
                      </span>
                    </button>
                  </li>
                )
              })}
            </ul>
          </nav>
          {selected?.id ? <RulesetDetail id={selected.id} summary={selected} versions={versionsOf(all, selected.code)} onSelect={select} /> : null}
        </div>
      )}
    </div>
  )
}

function RulesetDetail({ id, summary, versions, onSelect }: { id: string; summary: RulesetSummary; versions: RulesetSummary[]; onSelect: (id: string | undefined) => void }) {
  const ruleset = useQuery(rulesetQuery(id))
  const data: Ruleset | undefined = ruleset.data
  const [filter, setFilter] = useState('')
  const definitions = definitionRules(data?.definition)
  const needle = filter.trim().toLowerCase()
  const rules = (data?.rules ?? []).filter(
    (rule) => !needle || (rule.eventType ?? '').toLowerCase().includes(needle) || (rule.ruleId ?? '').toLowerCase().includes(needle),
  )

  return (
    <section className="min-w-0 space-y-4" aria-labelledby="ruleset-title" data-testid="postingrules-detail">
      <div className="panel space-y-3 p-4">
        <div className="flex flex-wrap items-center gap-2">
          <h2 id="ruleset-title" className="text-base font-semibold">
            <span className="code-id">{summary.code}</span>
          </h2>
          <StatusChip size="md" {...statusChipProps(RULESET_STATUS, summary.state)} data-testid="postingrules-state" />
          <StatusChip tone="neutral" label={tOr(`postingrules.kind.${summary.kind}`, summary.kind ?? '')} />
        </div>
        {summary.nameEn || summary.nameAr ? (
          <p className="flex flex-wrap gap-3 text-[13px] text-ink-2">
            {summary.nameEn ? <BidiText>{summary.nameEn}</BidiText> : null}
            {summary.nameAr ? (
              <span lang="ar" dir="auto" className="font-arabic">
                {summary.nameAr}
              </span>
            ) : null}
          </p>
        ) : null}
        <KeyValue
          columns={3}
          items={[
            { label: t('postingrules.versionLabel'), value: summary.versionNo ?? 1, numeric: true },
            {
              label: t('postingrules.effective'),
              value: summary.effectiveFrom ? (
                <span>
                  <BusinessDate value={summary.effectiveFrom} />
                  {summary.effectiveTo ? (
                    <>
                      {' – '}
                      <BusinessDate value={summary.effectiveTo} />
                    </>
                  ) : null}
                </span>
              ) : (
                '—'
              ),
            },
            { label: t('postingrules.countryPack'), value: summary.countryPack ?? '—', mono: true },
            { label: t('postingrules.fingerprint'), value: summary.definitionSha256 ? <CodeId value={summary.definitionSha256.slice(0, 16)} title={summary.definitionSha256} /> : '—' },
          ]}
        />
        {versions.length > 1 ? (
          <div>
            <h3 className="eyebrow mb-1">{t('postingrules.versions')}</h3>
            <ul className="flex flex-wrap gap-2" aria-label={t('postingrules.versionsLabel', { code: summary.code ?? '' })}>
              {versions.map((version) => (
                <li key={version.id}>
                  <button
                    type="button"
                    onClick={() => onSelect(version.id)}
                    aria-current={version.id === summary.id ? 'true' : undefined}
                    className={cn('inline-flex items-center gap-1.5 rounded-md border border-line px-2 py-1 text-xs hover:bg-hover', version.id === summary.id && 'border-money-line bg-money-subtle')}
                  >
                    {t('postingrules.version', { version: version.versionNo ?? 1 })}
                    <StatusChip {...statusChipProps(RULESET_STATUS, version.state)} />
                    <span className="text-ink-3">{effectiveText(version)}</span>
                  </button>
                </li>
              ))}
            </ul>
          </div>
        ) : null}
      </div>

      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 className="text-sm font-semibold">{t('postingrules.rules')}</h3>
        <Input
          type="search"
          value={filter}
          onChange={(event) => setFilter(event.target.value)}
          placeholder={t('postingrules.rules.filterPlaceholder')}
          aria-label={t('postingrules.rules.filter')}
          className="h-7 w-56 text-xs"
          data-testid="postingrules-filter"
        />
      </div>
      {ruleset.isPending ? (
        <Skeleton className="h-48 w-full" />
      ) : ruleset.error ? (
        <ProblemAlert error={ruleset.error} onRetry={() => void ruleset.refetch()} />
      ) : rules.length === 0 ? (
        <p className="text-[13px] text-ink-3">{t('postingrules.rules.none')}</p>
      ) : (
        <ol className="space-y-3">
          {rules.map((rule) => (
            <RuleCard key={rule.ruleId} rule={rule} definition={rule.ruleId ? definitions.get(rule.ruleId) : undefined} />
          ))}
        </ol>
      )}
    </section>
  )
}

function RuleCard({ rule, definition }: { rule: RuleSummary; definition: RuleDefinition | undefined }) {
  const lines = definition?.lines ?? []
  return (
    <li className="panel p-3" data-testid={`postingrules-rule-${rule.ruleId}`}>
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <div className="flex flex-wrap items-baseline gap-2">
          <span className="code-id text-[13px] font-semibold">{rule.eventType}</span>
          <span className="code-id text-xs text-ink-3">{rule.ruleId}</span>
        </div>
        <span className="text-xs text-ink-3">{t('postingrules.rule.lines', { count: rule.lineCount ?? lines.length })}</span>
      </div>
      {rule.description ? <BidiText as="p" className="mt-1 text-[13px] text-ink-2">{rule.description}</BidiText> : null}
      <p className="mt-1 text-xs text-ink-2">
        <span className="text-ink-3">{t('postingrules.rule.when')}: </span>
        <span className="code-id">{definition?.when !== undefined ? conditionText(definition.when) : t('postingrules.rule.always')}</span>
      </p>
      {definition?.reverse ? (
        <p className="mt-1 text-xs text-ink-2">{t('postingrules.rule.reverse', { key: definition.reverse.eventKey ?? '' })}</p>
      ) : null}
      {lines.length > 0 ? (
        <div tabIndex={0} role="region" aria-label={t('postingrules.line.account')} className="mt-2 overflow-x-auto">
          <table className="w-full min-w-[40rem] text-xs">
            <thead className="bg-subtle text-ink-2">
              <tr>
                <th scope="col" className="px-2 py-1 text-start font-medium">{t('postingrules.line.account')}</th>
                <th scope="col" className="px-2 py-1 text-start font-medium">{t('postingrules.line.amount')}</th>
                <th scope="col" className="px-2 py-1 text-start font-medium">{t('postingrules.line.key')}</th>
                <th scope="col" className="px-2 py-1 text-start font-medium">{t('postingrules.line.when')}</th>
              </tr>
            </thead>
            <tbody>
              {lines.map((line, index) => (
                <LineRow key={index} line={line} />
              ))}
            </tbody>
          </table>
        </div>
      ) : !definition && (rule.accounts?.length ?? 0) > 0 ? (
        <p className="mt-2 text-xs text-ink-3">
          {t('postingrules.rule.accounts')}: <span className="code-id">{rule.accounts?.join(', ')}</span>
          <span className="block">{t('postingrules.definitionMissing')}</span>
        </p>
      ) : null}
    </li>
  )
}

function LineRow({ line }: { line: LineTemplate }) {
  const notes: string[] = []
  if (line.forEach) notes.push(`${t('postingrules.line.each')} ${line.forEach}`)
  if (line.aggregate) notes.push(t('postingrules.line.aggregate'))
  if (line.taxCode !== undefined) notes.push(`${t('postingrules.line.tax')} ${keyText(line.taxCode).replace(/^<|>$/g, '')}`)
  if (line.kind && line.kind !== 'NORMAL') notes.push(`${t('postingrules.line.kind')} ${line.kind}`)
  return (
    <tr className="border-t border-line align-top">
      <td className="px-2 py-1">
        <span className="code-id">{accountText(line.account)}</span>
        {line.overflow ? (
          <span className="block text-ink-3">{t('postingrules.line.overflow', { account: accountText(line.overflow.account), key: keyText(line.overflow.key) })}</span>
        ) : null}
      </td>
      <td className="px-2 py-1">
        <span className="code-id">{amountText(line.amount)}</span>
        {notes.length > 0 ? <span className="block text-ink-3">{notes.join(' · ')}</span> : null}
      </td>
      <td className="px-2 py-1">{line.key !== undefined && line.key !== null ? <span className="code-id">{keyText(line.key)}</span> : <span className="text-ink-3">{'—'}</span>}</td>
      <td className="px-2 py-1">{line.when !== undefined ? <span className="code-id">{conditionText(line.when)}</span> : <span className="text-ink-3">{'—'}</span>}</td>
    </tr>
  )
}
