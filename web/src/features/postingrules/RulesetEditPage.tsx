import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { useParams } from 'react-router'
import { Money } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { StatusChip } from '@/components/kit/StatusChip'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { Skeleton } from '@/components/ui/skeleton'
import { Textarea } from '@/components/ui/textarea'
import { useSession } from '@/features/auth/session'
import { periodsQuery } from '@/features/ledger/api'
import { diffRows, failedCount, postingRuleKeys, type RulesetDetail, rulesetQuery, type RulesetTransitionRequest } from '@/features/postingrules/api'
import { t } from '@/i18n'
import { api } from '@/lib/api'
import { flattenPages } from '@/lib/query'

/** r2b screen 21: definition editor, simulation (TB diff) and proposal of a DRAFT custom ruleset. */
export function RulesetEditPage() {
  const { id = '' } = useParams()
  const ruleset = useQuery(rulesetQuery(id))
  if (ruleset.isPending) return <Skeleton className="h-64 w-full" />
  if (ruleset.error) return <ProblemAlert error={ruleset.error} onRetry={() => void ruleset.refetch()} />
  return <Editor key={`${ruleset.data.id}:${ruleset.data.version}`} id={id} initial={JSON.stringify(ruleset.data.definition ?? {}, null, 2)} state={ruleset.data.state} version={ruleset.data.version ?? 0} title={`${ruleset.data.code} v${ruleset.data.versionNo}`} />
}

function Editor({ id, initial, state, version, title }: { id: string; initial: string; state?: string; version: number; title: string }) {
  const { can } = useSession()
  const queryClient = useQueryClient()
  const periods = useInfiniteQuery(periodsQuery)
  const [text, setText] = useState(initial)
  const [periodId, setPeriodId] = useState('')
  const [effectiveFrom, setEffectiveFrom] = useState('')
  const [reason, setReason] = useState('')
  const [current, setCurrent] = useState<{ state?: string; version: number }>({ state, version })
  const [result, setResult] = useState<unknown>(null)
  const [jsonError, setJsonError] = useState<string | null>(null)
  const editable = can('rules:author') && (current.state === 'DRAFT' || current.state === 'SIMULATED')
  const done = (detail: RulesetDetail) => {
    setCurrent({ state: detail.state, version: detail.version ?? current.version })
    void queryClient.invalidateQueries({ queryKey: postingRuleKeys.all })
  }
  const save = useMutation({
    mutationFn: (definition: unknown) => api.put<RulesetDetail>(`/api/posting-rulesets/${encodeURIComponent(id)}`, { definition }, { ifMatch: current.version }),
    meta: { silentError: true },
    onSuccess: done,
  })
  const transition = useMutation({
    mutationFn: (body: RulesetTransitionRequest) => api.post<RulesetDetail>(`/api/posting-rulesets/${encodeURIComponent(id)}/transitions`, body, { ifMatch: current.version }),
    meta: { silentError: true },
    onSuccess: (detail) => {
      if (detail.simulationResult) setResult(detail.simulationResult)
      done(detail)
    },
  })
  const error = save.error ?? transition.error

  function onSave() {
    try {
      const definition = JSON.parse(text) as unknown
      setJsonError(null)
      save.mutate(definition)
    } catch (e) {
      setJsonError(String(e))
    }
  }

  return (
    <div className="space-y-4">
      <PageHeader eyebrow={t('postingrules.edit.eyebrow')} title={title} meta={<StatusChip tone="neutral" label={current.state ?? ''} state={current.state} data-testid="rules-state" />} />
      <Textarea className="min-h-80 font-mono text-xs" value={text} onChange={(e) => setText(e.target.value)} readOnly={!editable} aria-label={t('postingrules.edit.definition')} data-testid="rules-definition" />
      {jsonError ? <p className="text-sm text-negative">{jsonError}</p> : null}
      {error ? <ProblemAlert error={error} /> : null}
      <div className="flex flex-wrap items-end gap-3">
        <Button onClick={onSave} disabled={!editable || save.isPending} data-testid="rules-save">
          {t('postingrules.edit.save')}
        </Button>
        <div className="space-y-1">
          <Label htmlFor="rules-period">{t('postingrules.edit.period')}</Label>
          <select id="rules-period" className="h-8 rounded-md border px-2 text-sm" value={periodId} onChange={(e) => setPeriodId(e.target.value)} data-testid="rules-period">
            <option value="">—</option>
            {flattenPages(periods.data).map((p) => (
              <option key={p.id} value={p.id}>
                {p.code}
              </option>
            ))}
          </select>
        </div>
        <Button variant="outline" disabled={!editable || !periodId || transition.isPending} onClick={() => transition.mutate({ to: 'SIMULATED', periodId })} data-testid="rules-simulate">
          {t('postingrules.edit.simulate')}
        </Button>
      </div>
      {result ? (
        <div className="panel p-3" data-testid="rules-diff" data-failed={failedCount(result)}>
          <table className="w-full text-sm">
            <thead>
              <tr className="text-xs text-ink-muted">
                <th className="text-start">{t('postingrules.edit.account')}</th>
                <th className="text-end">{t('postingrules.edit.live')}</th>
                <th className="text-end">{t('postingrules.edit.simulated')}</th>
                <th className="text-end">{t('postingrules.edit.difference')}</th>
              </tr>
            </thead>
            <tbody>
              {diffRows(result).map((row) => (
                <tr key={row.accountId} data-testid={`rules-diff-${row.accountCode ?? row.accountId}`}>
                  <td>
                    {row.accountCode} {row.nameEn}
                  </td>
                  <td className="text-end">
                    <Money minor={row.liveDebitMinor - row.liveCreditMinor} currency="EGP" />
                  </td>
                  <td className="text-end">
                    <Money minor={row.simulatedDebitMinor - row.simulatedCreditMinor} currency="EGP" />
                  </td>
                  <td className="text-end">
                    <Money minor={row.differenceMinor} currency="EGP" />
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          {diffRows(result).length === 0 ? <p className="text-sm">{t('postingrules.edit.noDiff')}</p> : null}
        </div>
      ) : null}
      <div className="flex flex-wrap items-end gap-3">
        <div className="space-y-1">
          <Label htmlFor="rules-effective">{t('postingrules.edit.effectiveFrom')}</Label>
          <Input id="rules-effective" type="date" value={effectiveFrom} onChange={(e) => setEffectiveFrom(e.target.value)} data-testid="rules-effective-from" />
        </div>
        <div className="min-w-64 flex-1 space-y-1">
          <Label htmlFor="rules-reason">{t('postingrules.edit.reason')}</Label>
          <Input id="rules-reason" value={reason} onChange={(e) => setReason(e.target.value)} data-testid="rules-reason" />
        </div>
        <Button disabled={current.state !== 'SIMULATED' || !effectiveFrom || reason.trim().length < 5 || transition.isPending} onClick={() => transition.mutate({ to: 'PROPOSED', effectiveFrom, reason })} data-testid="rules-propose">
          {t('postingrules.edit.propose')}
        </Button>
      </div>
    </div>
  )
}
