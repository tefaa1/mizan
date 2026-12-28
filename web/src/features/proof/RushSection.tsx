import type { ReactNode } from 'react'
import { ProblemAlert, StatusChip } from '@/components/kit'
import { Button } from '@/components/ui/button'
import { isCount, type ProofRush } from '@/features/proof/proof-model'
import { Artifact, Missing, Section } from '@/features/proof/proof-parts'
import { readRushSummary, type RushProgress, type RushSummary } from '@/features/proof/rush-model'
import { tp } from '@/features/proof/tp'
import type { Rush } from '@/features/proof/use-rush'
import { formatNumber } from '@/i18n'
import { humanize } from '@/lib/format'

function Facts({ facts }: { facts: [string, ReactNode][] }) {
  return (
    <dl className="grid grid-cols-2 gap-3 text-[13px] sm:grid-cols-3">
      {facts.map(([label, value]) => (
        <div key={label}>
          <dt className="text-xs text-ink-3">{label}</dt>
          <dd className="font-medium tabular-nums">{value}</dd>
        </div>
      ))}
    </dl>
  )
}

const plain = (value: number | null) => (isCount(value) ? formatNumber(value, { maximumFractionDigits: 1 }) : <Missing />)
const seconds = (value: number | null) => (isCount(value) ? tp('proof.rush.seconds', { value: formatNumber(value, { maximumFractionDigits: 1 }) }) : <Missing />)

function Progress({ progress }: { progress: RushProgress }) {
  return (
    <Facts
      facts={[
        [tp('proof.rush.phase'), progress.phase ? humanize(progress.phase) : <Missing key="phase" />],
        [
          tp('proof.rush.processed'),
          isCount(progress.processed) && isCount(progress.submitted)
            ? tp('proof.rush.processedOf', { processed: formatNumber(progress.processed), submitted: formatNumber(progress.submitted) })
            : plain(progress.processed),
        ],
        [tp('proof.rush.postings'), plain(progress.postings)],
        [tp('proof.rush.numberingLag'), seconds(progress.numberingLagSeconds)],
        [tp('proof.rush.chainerLag'), seconds(progress.chainerLagSeconds)],
        [tp('proof.rush.violations'), plain(progress.invariantViolations)],
      ]}
    />
  )
}

/** `verdict` false: a contended benchmark run shows its numbers but never a pass. */
function Summary({ summary, verdict = true }: { summary: RushSummary; verdict?: boolean }) {
  return (
    <div className="space-y-3">
      {!verdict ? (
        <p className="text-[13px] text-ink-3">{tp('proof.bench.contended')}</p>
      ) : summary.pass !== null ? (
        <StatusChip tone={summary.pass ? 'positive' : 'negative'} label={tp(summary.pass ? 'proof.spikes.PASS' : 'proof.spikes.MISS')} state={summary.pass ? 'PASS' : 'MISS'} />
      ) : null}
      <Facts
        facts={[
          [tp('proof.rush.numberingLagMax'), seconds(summary.numberingLagMaxSeconds)],
          [tp('proof.rush.chainerLagMax'), seconds(summary.chainerLagMaxSeconds)],
          [tp('proof.rush.violations'), plain(summary.invariantViolationsMax)],
          [tp('proof.rush.failedWork'), plain(summary.failedWork)],
          [tp('proof.rush.postings'), plain(summary.postings)],
          [tp('proof.rush.postingsPerS'), plain(summary.postingsPerSecond)],
          [tp('proof.rush.duration'), seconds(summary.durationSeconds)],
        ]}
      />
    </div>
  )
}

export function RushSection({ artifact, rush }: { artifact: ProofRush | null | undefined; rush: Rush }) {
  const benched = readRushSummary(artifact?.summary)
  const { summary, progress, state } = rush
  return (
    <Section id="proof-rush-heading" title={tp('proof.rush.heading')} summary={tp('proof.rush.summary')}>
      <div className="grid gap-3 lg:grid-cols-2" data-testid="proof-rush" data-state={state}>
        <div className="panel flex flex-col gap-3 p-3">
          <p className="eyebrow">{tp('proof.rush.live')}</p>
          {!rush.signedIn ? (
            <p className="text-[13px] text-ink-3">{tp('proof.rush.signedOut')}</p>
          ) : (
            <>
              <div className="flex flex-wrap items-center gap-3">
                <Button size="sm" onClick={rush.start} disabled={rush.starting || state === 'RUNNING' || state === 'COMPLETED'} data-testid="proof-rush-start">
                  {tp('proof.rush.start')}
                </Button>
                <p className="text-xs text-ink-3">{tp('proof.rush.once')}</p>
              </div>
              {rush.error ? <ProblemAlert error={rush.error} /> : null}
              {state === 'RUNNING' ? (
                <div className="space-y-2" data-testid="proof-rush-progress" aria-live="polite">
                  <p className="text-[13px] text-ink-2">{tp('proof.rush.running')}</p>
                  {progress ? <Progress progress={progress} /> : null}
                </div>
              ) : null}
              {state === 'FAILED' ? <p className="text-[13px] text-negative">{tp('proof.rush.failed')}</p> : null}
              {state === 'COMPLETED' ? (
                <div
                  data-testid="proof-rush-result"
                  data-numbering-lag-max={summary?.numberingLagMaxSeconds ?? undefined}
                  data-chainer-lag-max={summary?.chainerLagMaxSeconds ?? undefined}
                  data-violations={summary?.invariantViolationsMax ?? undefined}
                >
                  {summary ? <Summary summary={summary} /> : <Missing />}
                </div>
              ) : null}
            </>
          )}
        </div>
        <div className="panel flex flex-col gap-3 p-3" data-testid="proof-rush-artifact">
          <p className="eyebrow">{[tp('proof.rush.artifact'), artifact?.profile].filter(Boolean).join(', ')}</p>
          {benched ? <Summary summary={benched} verdict={artifact?.stamp?.quiet === true} /> : <Missing note={artifact?.missing} />}
          <Artifact file={artifact?.source} stamp={artifact?.stamp} />
        </div>
      </div>
    </Section>
  )
}
