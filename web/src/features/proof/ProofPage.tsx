import { useQuery } from '@tanstack/react-query'
import { CircleCheck, CircleX, ShieldCheck } from 'lucide-react'
import type { ReactNode } from 'react'
import { Link } from 'react-router'
import { CodeId, ProblemAlert, StatusChip } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import {
  gaugeValue,
  type InvariantCheck,
  type InvariantGauge,
  invariantGauges,
  isCount,
  PROOF_JSON_URL,
  type ProofJson,
  type ProofRls,
  type ProofSpike,
  type ProofTestCounts,
  q,
  readProofJson,
} from '@/features/proof/proof-model'
import { Artifact, Missing, Section } from '@/features/proof/proof-parts'
import { AiEvalsSection, AiSpendSection, BenchmarksSection, DetectorsSection, ForecastSection, TourMatrixSection } from '@/features/proof/R3Sections'
import { RushSection } from '@/features/proof/RushSection'
import { type ProofMessageKey, tp } from '@/features/proof/tp'
import { LIVE_INVARIANTS_KEY, useRush } from '@/features/proof/use-rush'
import { useDocumentTitle } from '@/hooks/use-document-title'
import { formatDateTime, formatNumber, tOr } from '@/i18n'
import { apiGet, isProblemError } from '@/lib/api'
import { humanize } from '@/lib/format'
import { cn } from '@/lib/utils'

/** GET /proof/proof.json, fresh on every visit (the file changes with each build). */
async function fetchProofJson(signal: AbortSignal): Promise<ProofJson> {
  const response = await fetch(PROOF_JSON_URL, { signal, cache: 'no-store', headers: { Accept: 'application/json' } })
  if (!response.ok) throw new Error(`${PROOF_JSON_URL}: HTTP ${response.status}`)
  return readProofJson(await response.json())
}

type LiveInvariants = { state: 'signed-out' } | { state: 'ok'; checks: InvariantCheck[] } | { state: 'error'; reason: string }

/** GET /api/invariants for the visitor's own sandbox; a 401 just means "not signed in" on this public page. */
async function fetchLiveInvariants(signal: AbortSignal): Promise<LiveInvariants> {
  try {
    const checks = await apiGet<InvariantCheck[]>('/api/invariants', { signal, notifyOnUnauthorized: false })
    return { state: 'ok', checks: Array.isArray(checks) ? checks : [] }
  } catch (error) {
    if (isProblemError(error) && error.status === 401) return { state: 'signed-out' }
    return { state: 'error', reason: isProblemError(error) ? error.title : String(error) }
  }
}

function ViolationCount({ value, note }: { value: number | null; note?: string | null }) {
  if (value === null) return <Missing note={note} />
  const holds = value === 0
  return (
    <StatusChip
      tone={holds ? 'positive' : 'negative'}
      icon={holds ? CircleCheck : CircleX}
      label={holds ? tp('proof.invariants.holds') : tp('proof.invariants.violated', { count: value })}
      state={holds ? 'HOLDS' : 'VIOLATED'}
    />
  )
}

function Gauge({ gauge, live, seedNote }: { gauge: InvariantGauge; live: LiveInvariants | undefined; seedNote: string | null | undefined }) {
  const value = gaugeValue(gauge)
  return (
    <li
      className={cn('panel flex flex-col gap-2 p-3', value !== null && value > 0 && 'border-negative-line')}
      data-testid={`proof-invariant-${q(gauge.id)}`}
      data-violations={value === null ? undefined : String(value)}
      data-seed-violations={gauge.seed === null ? undefined : String(gauge.seed)}
      data-live-violations={gauge.live === undefined || gauge.live === null ? undefined : String(gauge.live)}
    >
      <p className="text-[13px] font-medium text-ink">{gauge.label}</p>
      <CodeId value={gauge.id} className="text-[11px]" />
      <dl className="space-y-1 text-[13px]">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <dt className="text-ink-3">{tp('proof.invariants.seed')}</dt>
          <dd>
            <ViolationCount value={gauge.seed} note={gauge.seed === null ? seedNote : null} />
          </dd>
        </div>
        {live?.state === 'ok' ? (
          <div className="flex flex-wrap items-center justify-between gap-2">
            <dt className="text-ink-3">{tp('proof.invariants.live')}</dt>
            <dd>{gauge.live === undefined ? <Missing /> : <ViolationCount value={gauge.live} />}</dd>
          </div>
        ) : null}
      </dl>
    </li>
  )
}

function InvariantsSection({ proof, live, liveSource }: { proof: ProofJson; live: LiveInvariants | undefined; liveSource: string }) {
  const artifact = proof.invariants
  const gauges = invariantGauges(artifact, live?.state === 'ok' ? live.checks : undefined)
  return (
    <Section id="proof-invariants" title={tp('proof.invariants.heading')} summary={tp('proof.invariants.summary')}>
      <div className="space-y-2" data-testid="proof-invariants">
        {!artifact || artifact.checks === null ? (
          <p className="text-[13px]">
            <Missing note={artifact?.missing ?? null} />
          </p>
        ) : null}
        {gauges.length > 0 ? (
          <ul className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3">
            {gauges.map((gauge) => (
              <Gauge key={gauge.id} gauge={gauge} live={live} seedNote={artifact?.missing} />
            ))}
          </ul>
        ) : artifact?.checks ? (
          <p className="text-[13px] text-ink-3">{tp('proof.invariants.none')}</p>
        ) : null}
        <div className="flex flex-wrap gap-x-4 text-[11px] text-ink-3">
          {artifact?.source ? <Artifact file={artifact.source} /> : null}
          {live?.state === 'ok' ? <Artifact file={liveSource} /> : null}
        </div>
        {live?.state === 'signed-out' ? <p className="text-[13px] text-ink-3">{tp('proof.invariants.liveSignedOut')}</p> : null}
        {live?.state === 'error' ? <p className="text-[13px] text-ink-3">{tp('proof.invariants.liveError', { reason: live.reason })}</p> : null}
      </div>
    </Section>
  )
}

const RLS_KINDS = ['table', 'partition', 'view', 'matview', 'foreign'] as const

function RlsSection({ rls }: { rls: ProofRls | null | undefined }) {
  const uncovered = rls?.uncovered
  const readable = rls?.readable
  return (
    <Section id="proof-rls" title={tp('proof.rls.heading')} summary={tp('proof.rls.summary')}>
      <div
        className={cn('panel flex flex-col gap-3 p-4', Array.isArray(uncovered) && uncovered.length > 0 && 'border-negative-line')}
        data-testid="proof-rls-coverage"
        data-uncovered={Array.isArray(uncovered) ? String(uncovered.length) : undefined}
        data-covered={isCount(rls?.covered) ? String(rls.covered) : undefined}
      >
        {!rls ? (
          <Missing />
        ) : (
          <>
            <div className="flex flex-wrap items-center gap-3">
              {Array.isArray(uncovered) ? (
                uncovered.length === 0 ? (
                  <StatusChip tone="positive" icon={ShieldCheck} label={tp('proof.rls.allCovered')} state="COVERED" size="md" />
                ) : (
                  <StatusChip tone="negative" label={tp('proof.rls.someUncovered', { count: uncovered.length })} state="UNCOVERED" size="md" />
                )
              ) : (
                <Missing note={rls.missing} />
              )}
            </div>
            <dl className="grid grid-cols-2 gap-3 text-[13px] sm:grid-cols-4">
              <div>
                <dt className="eyebrow">{tp('proof.rls.covered')}</dt>
                <dd className="text-lg font-semibold tabular-nums">{isCount(rls.covered) ? formatNumber(rls.covered) : <Missing note={rls.missing} />}</dd>
              </div>
              <div>
                <dt className="eyebrow">{tp('proof.rls.uncovered')}</dt>
                <dd className="text-lg font-semibold tabular-nums">{Array.isArray(uncovered) ? formatNumber(uncovered.length) : <Missing note={rls.missing} />}</dd>
              </div>
              <div className="col-span-2">
                <dt className="eyebrow">{tp('proof.rls.readable')}</dt>
                <dd>
                  {readable ? (
                    <ul className="flex flex-wrap gap-x-3 gap-y-0.5">
                      {[...RLS_KINDS, ...Object.keys(readable).filter((kind) => !(RLS_KINDS as readonly string[]).includes(kind))].map((kind) =>
                        kind in readable ? (
                          <li key={kind} data-testid={`proof-rls-readable-${q(kind)}`}>
                            <span className="text-ink-3">{tOr(`proof.rls.kind.${kind}`, humanize(kind))}</span>{' '}
                            <span className="tabular-nums">{isCount(readable[kind]) ? formatNumber(readable[kind]) : tp('proof.missing')}</span>
                          </li>
                        ) : null,
                      )}
                    </ul>
                  ) : (
                    <Missing note={rls.missing} />
                  )}
                </dd>
              </div>
            </dl>
            {Array.isArray(uncovered) && uncovered.length > 0 ? (
              <ul className="flex flex-wrap gap-1.5">
                {uncovered.map((relation) => (
                  <li key={relation}>
                    <CodeId value={relation} />
                  </li>
                ))}
              </ul>
            ) : null}
            {rls.exceptions && rls.exceptions.length > 0 ? (
              <div className="space-y-1">
                <p className="eyebrow">{tp('proof.rls.exceptions')}</p>
                <ul className="space-y-0.5 text-[13px]">
                  {rls.exceptions.map((exception) => (
                    <li key={exception.relation} className="flex flex-wrap gap-2">
                      <CodeId value={exception.relation} />
                      <span className="text-ink-2">{exception.reason}</span>
                    </li>
                  ))}
                </ul>
              </div>
            ) : null}
            <Artifact file={rls.source} />
          </>
        )}
      </div>
    </Section>
  )
}

function TestsTile({ suite, counts }: { suite: string; counts: ProofTestCounts | null }) {
  const passed = counts && isCount(counts.passed) ? counts.passed : null
  const total = counts && isCount(counts.total) ? counts.total : null
  const candidates: [ProofMessageKey, unknown][] = [
    ['proof.tests.failed', counts?.failed],
    ['proof.tests.skipped', counts?.skipped],
    ['proof.tests.flaky', counts?.flaky],
  ]
  const extras = candidates.flatMap(([key, value]) => (isCount(value) && value > 0 ? [[key, value] as const] : []))
  const allPassed = passed !== null && total !== null && passed === total
  return (
    <li
      className="panel flex flex-col gap-1.5 p-3"
      data-testid={`proof-tests-${q(suite)}`}
      data-passed={passed === null ? undefined : String(passed)}
      data-total={total === null ? undefined : String(total)}
    >
      <p className="eyebrow">{tOr(`proof.tests.suite.${suite}`, humanize(suite))}</p>
      {passed !== null && total !== null ? (
        <p className={cn('text-lg font-semibold tabular-nums', allPassed ? 'text-money' : 'text-ink')}>
          {tp('proof.tests.passedOfTotal', { passed: String(passed), total: String(total) })}
        </p>
      ) : (
        <p className="text-[13px]">
          <Missing note={counts?.missing} />
        </p>
      )}
      {extras.length > 0 ? (
        <p className="text-xs text-ink-3">{extras.map(([key, value]) => tp(key, { count: value })).join(' · ')}</p>
      ) : null}
      <Artifact file={counts?.source ?? null} />
    </li>
  )
}

function TestsSection({ proof }: { proof: ProofJson }) {
  const suites = Object.entries(proof.tests ?? {})
  return (
    <Section id="proof-tests" title={tp('proof.tests.heading')} summary={tp('proof.tests.summary')}>
      {suites.length === 0 ? (
        <Missing />
      ) : (
        <ul className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-4">
          {suites.map(([suite, counts]) => (
            <TestsTile key={suite} suite={suite} counts={counts} />
          ))}
        </ul>
      )}
    </Section>
  )
}

function measuredText(spike: ProofSpike): string | null {
  const value = spike.measured
  if (value === null || value === undefined) return null
  if (typeof value === 'boolean') return value ? tp('proof.spikes.yes') : tp('proof.spikes.no')
  const text = typeof value === 'number' ? formatNumber(value, { maximumFractionDigits: 3 }) : value
  return spike.unit ? `${text} ${spike.unit}` : text
}

function SpikesSection({ spikes }: { spikes: ProofSpike[] | null | undefined }) {
  return (
    <Section id="proof-spikes" title={tp('proof.spikes.heading')} summary={tp('proof.spikes.summary')}>
      {!spikes || spikes.length === 0 ? (
        <Missing />
      ) : (
        <ul className="grid grid-cols-1 gap-3 sm:grid-cols-2">
          {spikes.map((spike) => {
            const measured = measuredText(spike)
            const state = spike.pass === true ? 'PASS' : spike.pass === false ? 'MISS' : 'MISSING'
            return (
              <li key={spike.id} className="panel flex flex-col gap-2 p-3" data-testid={`proof-spike-${q(spike.id)}`} data-pass={spike.pass === null ? undefined : String(spike.pass)}>
                <div className="flex flex-wrap items-start justify-between gap-2">
                  <p className="text-[13px] font-medium text-ink">
                    <span className="code-id me-1.5 text-ink-3 uppercase">{spike.id}</span>
                    {spike.name}
                  </p>
                  <StatusChip
                    tone={state === 'PASS' ? 'positive' : state === 'MISS' ? 'negative' : 'caution'}
                    label={tp(state === 'PASS' ? 'proof.spikes.PASS' : state === 'MISS' ? 'proof.spikes.MISS' : 'proof.spikes.MISSING')}
                    state={state}
                  />
                </div>
                <dl className="grid grid-cols-[auto_1fr] gap-x-3 gap-y-0.5 text-[13px]">
                  <dt className="text-ink-3">{tp('proof.spikes.target')}</dt>
                  <dd>{spike.target}</dd>
                  <dt className="text-ink-3">{tp('proof.spikes.measured')}</dt>
                  <dd className="tabular-nums">{measured ?? <Missing note={spike.missing} />}</dd>
                </dl>
                {measured !== null && spike.missing ? <p className="text-xs text-ink-3">{spike.missing}</p> : null}
                <Artifact file={spike.artifact} />
              </li>
            )
          })}
        </ul>
      )}
    </Section>
  )
}

function Stamp({ proof }: { proof: ProofJson }) {
  const stamp = proof.stamp
  const facts: { label: string; value: ReactNode }[] = []
  if (stamp.commit) {
    facts.push({
      label: tp('proof.stamp.commit'),
      value: (
        <>
          <CodeId value={stamp.commit} />
          {stamp.dirty ? <span className="ms-1 text-xs text-caution">({tp('proof.stamp.dirty')})</span> : null}
        </>
      ),
    })
  }
  if (stamp.date) facts.push({ label: tp('proof.stamp.date'), value: formatDateTime(stamp.date) })
  if (stamp.os) {
    facts.push({
      label: tp('proof.stamp.machine'),
      value: tp('proof.stamp.machineValue', { os: stamp.os, cpus: isCount(stamp.cpus) ? stamp.cpus : '?', memory: isCount(stamp.memoryGb) ? String(stamp.memoryGb) : '?' }),
    })
  }
  facts.push({ label: tp('proof.stamp.java'), value: stamp.java ? <CodeId value={stamp.java} /> : <Missing note={stamp.missing} /> })
  if (stamp.node) facts.push({ label: tp('proof.stamp.node'), value: <CodeId value={stamp.node} /> })
  return (
    <section aria-labelledby="proof-stamp" className="panel space-y-2 p-3" data-testid="proof-stamp">
      <h2 id="proof-stamp" className="eyebrow">
        {tp('proof.stamp.heading')}
      </h2>
      <dl className="flex flex-wrap gap-x-6 gap-y-1 text-[13px]">
        {facts.map((fact) => (
          <div key={fact.label} className="flex items-center gap-1.5">
            <dt className="text-ink-3">{fact.label}</dt>
            <dd>{fact.value}</dd>
          </div>
        ))}
      </dl>
      <Artifact file="proof/proof.json" />
    </section>
  )
}

/**
 * The public Proof page (SPEC 8.1, r3.md 8) at /proof. It renders only `/proof/proof.json` (built by
 * scripts/proof-artifacts.sh) and, when the visitor is signed in, their own sandbox live: `GET /api/invariants` and the
 * month-end rush. Eval and spend figures describe the build, so they show in every AI mode. A
 * value the build could not measure shows "missing" with the script's note, never a guessed number; the placeholder
 * file (stamp.generated false) shows "No artifacts yet" and no numbers.
 */
export function ProofPage() {
  useDocumentTitle(tp('proof.title'))
  const proof = useQuery({ queryKey: ['proof', 'proof.json'], queryFn: ({ signal }) => fetchProofJson(signal), retry: false, staleTime: 0 })
  const live = useQuery({ queryKey: LIVE_INVARIANTS_KEY, queryFn: ({ signal }) => fetchLiveInvariants(signal), retry: false, staleTime: 0 })
  const signedIn = live.data?.state === 'ok'
  const rush = useRush(signedIn)

  let body: ReactNode
  if (proof.isPending) {
    body = (
      <div className="space-y-3" aria-busy="true">
        <p className="text-[13px] text-ink-3">{tp('proof.loading')}</p>
        <Skeleton className="h-40 w-full bg-subtle" aria-hidden />
      </div>
    )
  } else if (proof.isError || !proof.data) {
    body = <ProblemAlert error={proof.error} title={tp('proof.loadError')} onRetry={() => void proof.refetch()} />
  } else if (!proof.data.stamp.generated) {
    body = (
      <>
        <div className="panel space-y-1 p-6 text-center" data-testid="proof-no-artifacts">
          <p className="text-base font-semibold text-ink">{tp('proof.noArtifacts')}</p>
          <p className="mx-auto max-w-xl text-[13px] text-ink-3">{tp('proof.noArtifactsDetail')}</p>
        </div>
        {signedIn ? <InvariantsSection proof={{ stamp: proof.data.stamp }} live={live.data} liveSource={tp('proof.invariants.liveSource')} /> : null}
        {signedIn ? <RushSection artifact={null} rush={rush} /> : null}
      </>
    )
  } else {
    body = (
      <>
        <Stamp proof={proof.data} />
        <InvariantsSection proof={proof.data} live={live.data} liveSource={tp('proof.invariants.liveSource')} />
        <RlsSection rls={proof.data.rls} />
        <TestsSection proof={proof.data} />
        <TourMatrixSection matrix={proof.data.tourMatrix} />
        <BenchmarksSection benchmarks={proof.data.benchmarks} />
        <RushSection artifact={proof.data.rush} rush={rush} />
        <DetectorsSection detectors={proof.data.detectors} />
        <ForecastSection forecast={proof.data.forecast} />
        <AiEvalsSection evals={proof.data.aiEvals} />
        <AiSpendSection spend={proof.data.aiSpend} liveRuns={proof.data.aiEvals?.items?.length ?? 0} />
        <SpikesSection spikes={proof.data.spikes} />
      </>
    )
  }

  return (
    <div className="min-h-svh bg-canvas">
      <header className="border-b border-line bg-surface">
        <div className="mx-auto flex max-w-6xl flex-wrap items-center justify-between gap-3 px-4 py-3">
          <Link to="/" className="text-sm font-semibold text-ink outline-none focus-visible:ring-2 focus-visible:ring-ring/40">
            {tp('proof.home')}
          </Link>
          <Link to={signedIn ? '/app' : '/login'} className="text-[13px] text-ink-2 underline-offset-2 outline-none hover:underline focus-visible:ring-2 focus-visible:ring-ring/40">
            {signedIn ? tp('proof.backOffice') : tp('proof.openDemo')}
          </Link>
        </div>
      </header>
      <main className="mx-auto max-w-6xl space-y-8 px-4 py-8" data-testid="proof-page">
        <div className="space-y-1">
          <h1 className="text-[22px] font-semibold text-ink">{tp('proof.title')}</h1>
          <p className="max-w-3xl text-[13px] text-pretty text-ink-2">{tp('proof.summary')}</p>
        </div>
        {body}
      </main>
    </div>
  )
}
