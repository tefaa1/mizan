import type { ReactNode } from 'react'
import { StatusChip } from '@/components/kit'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'
import {
  isCount,
  type ProofAiEvals,
  type ProofAiSpend,
  type ProofBenchmark,
  type ProofBenchmarks,
  type ProofDetectors,
  type ProofForecast,
  type ProofTourMatrix,
  q,
  type Ratio,
} from '@/features/proof/proof-model'
import { Artifact, Missing, Section } from '@/features/proof/proof-parts'
import { tp } from '@/features/proof/tp'
import { formatNumber } from '@/i18n'
import { humanize } from '@/lib/format'
import { cn } from '@/lib/utils'

function DataGrid({ head, children }: { head: string[]; children: ReactNode }) {
  return (
    <Table className="text-[13px]">
      <TableHeader>
        <TableRow>
          {head.map((label) => (
            <TableHead key={label}>{label}</TableHead>
          ))}
        </TableRow>
      </TableHeader>
      <TableBody>{children}</TableBody>
    </Table>
  )
}

const count = (value: number | null | undefined) => (isCount(value) ? formatNumber(value) : <Missing />)
const percent = (value: number) => `${formatNumber(value * 100, { maximumFractionDigits: 1 })}%`
const basisPoints = (value: number | null | undefined) => (isCount(value) ? percent(value / 10_000) : <Missing />)

function isRatio(value: unknown): value is Ratio {
  return typeof value === 'object' && value !== null && isCount((value as Ratio).k) && isCount((value as Ratio).n)
}

/** "38 / 40 (83.5% to 98.6%)": the count first, then its 95% bounds. */
function RatioText({ value }: { value: unknown }) {
  if (!isRatio(value)) return <Missing />
  const bounds = value.wilson95 ? `${percent(value.wilson95[0])} to ${percent(value.wilson95[1])}` : isCount(value.upper) ? `at most ${percent(value.upper)}` : null
  return (
    <span className="tabular-nums">
      {value.k} / {value.n}
      {bounds && value.n > 0 ? <span className="text-ink-3"> ({bounds})</span> : null}
    </span>
  )
}

export function TourMatrixSection({ matrix }: { matrix: ProofTourMatrix | null | undefined }) {
  return (
    <Section id="proof-tours" title={tp('proof.tours.heading')} summary={tp('proof.tours.summary')}>
      <div className="panel p-3" data-testid="proof-tour-matrix">
        {matrix?.runs ? (
          <DataGrid head={[tp('proof.tours.tour'), tp('proof.tours.mode'), tp('proof.tours.passed'), tp('proof.tours.rows'), tp('proof.tours.controls')]}>
            {matrix.runs.map((run) => (
              <TableRow key={`${run.tour}-${run.aiMode}`} data-testid={`proof-tour-${q(run.tour)}-${q(run.aiMode)}`}>
                <TableCell className="uppercase">{run.tour}</TableCell>
                <TableCell>{run.aiMode}</TableCell>
                <TableCell className="tabular-nums">
                  {count(run.passed)} / {count(run.total)}
                </TableCell>
                <TableCell className="tabular-nums">{count(run.aiCallRows)}</TableCell>
                <TableCell className="tabular-nums">{count(run.aiControls)}</TableCell>
              </TableRow>
            ))}
          </DataGrid>
        ) : (
          <Missing note={matrix?.missing} />
        )}
        <Artifact file={matrix?.source} stamp={matrix?.stamp} />
      </div>
    </Section>
  )
}

function BenchVerdict({ item, quiet }: { item: ProofBenchmark; quiet: boolean }) {
  if (item.measured === null) return null
  if (!quiet) return <span className="text-ink-3">{tp('proof.bench.contended')}</span>
  if (item.pass === null) return <span className="text-ink-3">{tp('proof.bench.smaller')}</span>
  return <StatusChip tone={item.pass ? 'positive' : 'negative'} label={tp(item.pass ? 'proof.spikes.PASS' : 'proof.spikes.MISS')} state={item.pass ? 'PASS' : 'MISS'} />
}

export function BenchmarksSection({ benchmarks }: { benchmarks: ProofBenchmarks | null | undefined }) {
  const quiet = benchmarks?.stamp?.quiet === true
  return (
    <Section id="proof-bench" title={tp('proof.bench.heading')} summary={tp('proof.bench.summary')}>
      <div className="panel p-3" data-testid="proof-benchmarks" data-quiet={benchmarks?.items ? String(quiet) : undefined}>
        {benchmarks?.items ? (
          <DataGrid head={[tp('proof.bench.operation'), tp('proof.bench.target'), tp('proof.bench.measured'), tp('proof.bench.statistic'), tp('proof.bench.verdict')]}>
            {benchmarks.items.map((item) => (
              <TableRow key={item.id} data-testid={`proof-benchmark-${q(item.id)}`} data-pass={quiet && item.pass !== null ? String(item.pass) : undefined} className={cn(!quiet && 'text-ink-3')}>
                <TableCell>{item.label}</TableCell>
                <TableCell>{item.target}</TableCell>
                <TableCell className="tabular-nums">{isCount(item.measured) ? `${formatNumber(item.measured, { maximumFractionDigits: 2 })} ${item.unit}` : <Missing note={item.missing} />}</TableCell>
                <TableCell>{item.statistic ? tp('proof.bench.samples', { statistic: item.statistic, samples: formatNumber(item.samples ?? 0) }) : null}</TableCell>
                <TableCell>
                  <BenchVerdict item={item} quiet={quiet} />
                </TableCell>
              </TableRow>
            ))}
          </DataGrid>
        ) : (
          <Missing note={benchmarks?.missing} />
        )}
        {benchmarks?.stamp?.dataset ? <p className="pt-2 text-xs text-ink-3">{tp('proof.bench.dataset', { dataset: benchmarks.stamp.dataset })}</p> : null}
        <Artifact file={benchmarks?.source} stamp={benchmarks?.stamp} />
      </div>
    </Section>
  )
}

export function DetectorsSection({ detectors }: { detectors: ProofDetectors | null | undefined }) {
  return (
    <Section id="proof-detector-metrics" title={tp('proof.detectors.heading')} summary={tp('proof.detectors.summary')}>
      <div className="panel space-y-3 p-3" data-testid="proof-detectors">
        <p className="eyebrow">{detectors?.label ?? 'synthetic, held-out'}</p>
        {detectors?.types ? (
          <DataGrid head={[tp('proof.detectors.type'), tp('proof.detectors.recall'), tp('proof.detectors.precision')]}>
            {detectors.types.map((row) => (
              <TableRow key={row.type} data-testid={`proof-detector-${q(row.type)}`}>
                <TableCell>{humanize(row.type)}</TableCell>
                <TableCell>
                  <RatioText value={row.recall} />
                </TableCell>
                <TableCell>
                  <RatioText value={row.precision} />
                </TableCell>
              </TableRow>
            ))}
          </DataGrid>
        ) : (
          <Missing note={detectors?.missing} />
        )}
        {detectors?.hardClass && detectors.hardClass.length > 0 ? (
          <DataGrid head={[tp('proof.detectors.hard'), tp('proof.detectors.recall')]}>
            {detectors.hardClass.map((row) => (
              <TableRow key={row.id} data-testid={`proof-detector-hard-${q(row.id)}`}>
                <TableCell>{humanize(row.id)}</TableCell>
                <TableCell>
                  <RatioText value={row.recall} />
                </TableCell>
              </TableRow>
            ))}
          </DataGrid>
        ) : null}
        <Artifact file={detectors?.source} stamp={detectors?.stamp} />
      </div>
    </Section>
  )
}

export function ForecastSection({ forecast }: { forecast: ProofForecast | null | undefined }) {
  const label = forecast?.label ?? 'simulation: generated history, not client data'
  return (
    <Section id="proof-forecast-accuracy" title={tp('proof.forecast.heading')} summary={tp('proof.forecast.summary')}>
      <div className="panel space-y-3 p-3" data-testid="proof-forecast">
        <p className="text-[13px] text-ink-2">
          {isCount(forecast?.backtests) ? tp('proof.forecast.scope', { label, scope: forecast.scope ?? 'inflows only', count: forecast.backtests }) : label}
        </p>
        {forecast?.horizons ? (
          <DataGrid head={[tp('proof.forecast.weeks'), tp('proof.forecast.wape'), tp('proof.forecast.bias'), tp('proof.forecast.coverage'), tp('proof.forecast.n')]}>
            {forecast.horizons.map((row) => (
              <TableRow key={row.weeks} className="tabular-nums">
                <TableCell>{row.weeks}</TableCell>
                <TableCell>{basisPoints(row.wapeBp)}</TableCell>
                <TableCell>{basisPoints(row.biasBp)}</TableCell>
                <TableCell>{basisPoints(row.coverageBp)}</TableCell>
                <TableCell>{count(row.n)}</TableCell>
              </TableRow>
            ))}
          </DataGrid>
        ) : (
          <Missing note={forecast?.missing} />
        )}
        <Artifact file={forecast?.source} stamp={forecast?.stamp} />
      </div>
    </Section>
  )
}

export function AiEvalsSection({ evals }: { evals: ProofAiEvals | null | undefined }) {
  const items = evals?.items ?? []
  const replay = evals?.replay
  return (
    <Section id="proof-ai-eval-results" title={tp('proof.ai.heading')} summary={tp('proof.ai.summary')}>
      <div className="space-y-3" data-testid="proof-ai-evals" data-status={evals?.status ?? 'no-live-run'}>
        {items.length === 0 ? <p className="panel p-3 text-[13px] text-ink-2">{tp('proof.ai.noRun')}</p> : null}
        {items.map((item) => (
          <div key={item.source ?? `${item.useCase}-${item.split}`} className="panel space-y-2 p-3" data-testid={`proof-ai-eval-${q(item.useCase ?? '')}`}>
            <p className="text-[13px] font-medium text-ink">{[item.useCase, item.split].filter(Boolean).join(', ')}</p>
            <p className="text-xs text-ink-3">{[item.model, item.effort, item.promptVersion, item.answeredModels ? Object.keys(item.answeredModels).join(', ') : null].filter(Boolean).join(' · ')}</p>
            <dl className="grid grid-cols-[auto_1fr] gap-x-4 gap-y-0.5 text-[13px]">
              {Object.entries(item.metrics ?? {})
                .filter(([, value]) => isRatio(value))
                .map(([key, value]) => (
                  <div key={key} className="contents">
                    <dt className="text-ink-3">{humanize(key)}</dt>
                    <dd>
                      <RatioText value={value} />
                    </dd>
                  </div>
                ))}
            </dl>
            {item.gate?.decision ? <p className="text-[13px]">{tp('proof.ai.gate', { decision: item.gate.decision })}</p> : null}
            <Artifact file={item.source} stamp={item.stamp} />
          </div>
        ))}
        <div className="panel space-y-1 p-3 text-[13px]" data-testid="proof-ai-replay" data-regressions={isCount(replay?.verdictRegressions) ? String(replay.verdictRegressions) : undefined}>
          <p className="eyebrow">{tp('proof.ai.replay')}</p>
          {isCount(replay?.cases) && isCount(replay.verdictRegressions) ? (
            <p>
              {tp('proof.ai.replayCases', { cases: replay.cases, regressions: replay.verdictRegressions })}
              {replay.byProvenance ? (
                <span className="text-ink-3">
                  {' '}
                  (
                  {Object.entries(replay.byProvenance)
                    .map(([provenance, n]) => tp('proof.ai.provenance', { count: n, provenance }))
                    .join(', ')}
                  )
                </span>
              ) : null}
            </p>
          ) : (
            <Missing note={replay?.missing} />
          )}
          <p className="text-xs text-ink-3">{tp('proof.ai.replayNote')}</p>
          <Artifact file={replay?.source} stamp={replay?.stamp} />
        </div>
      </div>
    </Section>
  )
}

export function AiSpendSection({ spend, liveRuns }: { spend: ProofAiSpend | null | undefined; liveRuns: number }) {
  const usd = (value: number | null | undefined) => (isCount(value) ? `$${formatNumber(value, { minimumFractionDigits: 2, maximumFractionDigits: 4 })}` : <Missing />)
  return (
    <Section id="proof-ai-spend-heading" title={tp('proof.spend.heading')} summary={tp('proof.spend.summary')}>
      <div className="panel space-y-2 p-3 text-[13px]" data-testid="proof-ai-spend">
        {spend && liveRuns > 0 ? (
          <dl className="grid grid-cols-1 gap-3 sm:grid-cols-3">
            <div>
              <dt className="eyebrow">{tp('proof.spend.total')}</dt>
              <dd className="tabular-nums">
                {usd(spend.liveUsd)} <span className="text-ink-3">({tp('proof.spend.calls', { count: spend.liveCalls ?? 0 })})</span>
              </dd>
            </div>
            <div>
              <dt className="eyebrow">{tp('proof.spend.layout')}</dt>
              <dd className="tabular-nums">{usd(spend.costPerOnboardedLayoutUsd)}</dd>
            </div>
            <div>
              <dt className="eyebrow">{tp('proof.spend.suggestion')}</dt>
              <dd className="tabular-nums">{usd(spend.costPerCorrectSuggestionUsd)}</dd>
              <dd className="text-xs text-ink-3">{tp('proof.spend.suggestionNote')}</dd>
            </div>
          </dl>
        ) : null}
        <p data-testid="proof-ai-spend-mock-excluded">{liveRuns > 0 ? tp('proof.spend.mockExcluded') : tp('proof.ai.noRun')}</p>
        <Artifact file={spend?.source} />
      </div>
    </Section>
  )
}
