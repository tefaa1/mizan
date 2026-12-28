// The R3 sections of proof.json (docs/spec/r3.md 8.2), used by proof-artifacts.mjs. Inputs, from the repository root:
//   e2e/artifacts/tour-matrix.json                   scripts/lib/tour-matrix.mjs
//   proof/bench/<date>-<host>.json                   scripts/bench.sh (committed; the newest by its stamp is used)
//   backend/target/artifacts/detector-eval.json      DetectorEvalIT
//   backend/target/artifacts/eval-replay.json        scripts/eval-replay.sh
//   eval/results/*.json                              scripts/eval-live.sh (committed; live model runs only)
// A missing artifact gives null values and a "missing" note. An artifact without a stamp (a date at least) is refused.
import fs from 'node:fs'
import path from 'node:path'

/** PRODUCT 8.4 as r3.md 8.3 lists it. `min`: the measured value must be at least the target, else at most. */
export const BENCHMARKS = [
  { id: 'first-boot', label: 'First boot to ready, with the seed template', target: '<= 180 s', targetValue: 180, unit: 's' },
  { id: 'open-demo', label: 'Open the demo, with the sandbox claim', target: 'p95 <= 2 s', targetValue: 2, unit: 's' },
  { id: 'clone', label: 'Sandbox clone', target: '<= 10 s', targetValue: 10, unit: 's' },
  { id: 'list-p95', label: 'List endpoints, 50 rows', target: 'p95 <= 300 ms', targetValue: 300, unit: 'ms' },
  { id: 'xlsx-50k', label: 'Courier XLSX, 50,000 rows', target: '<= 20 s', targetValue: 20, unit: 's' },
  { id: 'csv-200k', label: 'CSV, 200,000 rows', target: '<= 15 s', targetValue: 15, unit: 's' },
  { id: 'posting', label: 'Set-based posting', target: '>= 5,000 postings/s', targetValue: 5000, unit: 'postings/s', min: true },
  { id: 'automatch-20k', label: 'Auto-match 20,000 lines', target: '<= 30 s', targetValue: 30, unit: 's' },
  { id: 'tb-asof', label: 'Trial balance as of a date', target: 'p95 <= 1.5 s', targetValue: 1.5, unit: 's' },
  { id: 'vat-return', label: 'VAT return build, one month', target: '<= 5 s', targetValue: 5, unit: 's' },
  { id: 'forecast-13w', label: '13-week forecast run', target: '<= 10 s', targetValue: 10, unit: 's' },
  { id: 'cockpit', label: 'Cockpit', target: 'p95 <= 1 s', targetValue: 1, unit: 's' },
]

const object = (value) => typeof value === 'object' && value !== null && !Array.isArray(value)
const number = (value) => (typeof value === 'number' && Number.isFinite(value) ? value : null)

/** The committed form of one harness run (backend/target/bench/raw.json, ProofBench) plus the machine's stamp. */
export function assembleBench(raw, stamp, quiet) {
  const measured = new Map((raw.items ?? []).map((item) => [item.id, item]))
  const { generated: _generated, ...machine } = stamp
  return {
    stamp: { ...machine, postgres: raw.postgres ?? null, dataset: raw.dataset ?? null, quiet },
    items: BENCHMARKS.map(({ min, ...entry }) => {
      const item = measured.get(entry.id)
      if (!item || number(item.measured) === null) {
        return { ...entry, measured: null, pass: null, missing: 'the bench harness does not measure it yet' }
      }
      const meets = min ? item.measured >= entry.targetValue : item.measured <= entry.targetValue
      return {
        ...entry,
        measured: item.measured,
        statistic: item.statistic ?? null,
        samples: item.samples ?? null,
        dataset: item.dataset ?? null,
        atTargetScale: item.atTargetScale === true,
        // No verdict from a contended machine, nor from a data set smaller than the one the target is written for.
        pass: quiet && item.atTargetScale === true ? meets : null,
      }
    }),
    rush: raw.rush ?? null,
    forecast: raw.forecast ?? null,
  }
}

export function r3Sections({ root, artifactsDir, readJson, show }) {
  const problems = []
  /** Reads an artifact and its stamp; an unstamped one is a problem, which fails the script. */
  const read = (file) => {
    const json = readJson(file)
    if (json.missing) return json
    const value = json.value
    const stamp = object(value?.stamp) ? value.stamp : {}
    const date = stamp.date ?? value?.date ?? value?.generatedAt ?? value?.generated
    if (!object(value) || typeof date !== 'string') {
      problems.push(`${show(file)} carries no stamp (a date at least)`)
      return { missing: `${show(file)} carries no stamp` }
    }
    const hardware = object(value.hardware) ? value.hardware : {}
    const commit = stamp.commit ?? value.commit
    const machine = stamp.os ?? stamp.osName ?? hardware.os
    return { value, stamp: { ...hardware, ...stamp, ...(machine ? { os: machine } : {}), ...(commit ? { commit } : {}), date } }
  }
  const jsonFiles = (dir) =>
    fs.existsSync(dir) ? fs.readdirSync(dir).filter((name) => name.endsWith('.json')).sort().map((name) => path.join(dir, name)) : []

  const matrixFile = path.join(root, 'e2e', 'artifacts', 'tour-matrix.json')
  const matrix = read(matrixFile)
  const tourMatrix = matrix.missing
    ? { source: show(matrixFile), runs: null, missing: matrix.missing }
    : { source: show(matrixFile), stamp: matrix.stamp, runs: matrix.value.runs ?? [] }

  const benchDir = path.join(root, 'proof', 'bench')
  const benches = jsonFiles(benchDir)
    .map((file) => ({ file, ...read(file) }))
    .filter((bench) => !bench.missing)
    .sort((a, b) => Date.parse(b.stamp.date) - Date.parse(a.stamp.date))
  const bench = benches[0]
  const source = bench ? show(bench.file) : 'proof/bench/*.json'
  const noBench = 'no benchmark run committed under proof/bench (scripts/bench.sh)'
  const benchmarks = bench
    ? { source, stamp: bench.stamp, items: bench.value.items ?? [] }
    : { source, items: null, missing: noBench }
  const benchRush = bench?.value.rush
  const rush = object(benchRush?.summary)
    ? { source: `${source}#rush`, stamp: bench.stamp, profile: benchRush.started?.profile ?? null, summary: benchRush.summary }
    : { source: `${source}#rush`, summary: null, missing: bench ? (benchRush?.missing ?? 'the run has no rush') : noBench }
  const history = bench?.value.forecast
  const label = 'simulation: generated history, not client data'
  const forecast = history?.horizons?.length
    ? { source: `${source}#forecast`, stamp: bench.stamp, label, scope: 'inflows only', backtests: history.backtests, horizons: history.horizons }
    : { source: `${source}#forecast`, label, scope: 'inflows only', backtests: null, horizons: null, missing: bench ? 'the run has no scored backtest' : noBench }

  const detectorFile = path.join(artifactsDir, 'detector-eval.json')
  const detector = read(detectorFile)
  const detectors = detector.missing
    ? { source: show(detectorFile), label: 'synthetic, held-out', types: null, hardClass: null, missing: detector.missing }
    : {
        source: show(detectorFile),
        stamp: detector.stamp,
        label: 'synthetic, held-out',
        generator: detector.value.generator ?? null,
        types: detector.value.types ?? [],
        hardClass: detector.value.hardClass ?? [],
      }

  const replayFile = path.join(artifactsDir, 'eval-replay.json')
  const replay = read(replayFile)
  const results = jsonFiles(path.join(root, 'eval', 'results')).map((file) => ({ file, ...read(file) })).filter((r) => !r.missing)
  const aiEvals = {
    status: results.length > 0 ? 'live' : 'no-live-run',
    items: results.map(({ file, value, stamp }) => ({
      source: show(file),
      stamp,
      ...Object.fromEntries(
        ['useCase', 'split', 'model', 'answeredModels', 'effort', 'promptVersion', 'metrics', 'baseline', 'gate'].map((key) => [key, value[key] ?? null]),
      ),
    })),
    replay: replay.missing
      ? { source: show(replayFile), cases: null, byProvenance: null, verdictRegressions: null, missing: replay.missing }
      : {
          source: show(replayFile),
          stamp: replay.stamp,
          cases: number(replay.value.cases),
          byProvenance: replay.value.byProvenance ?? null,
          verdictRegressions: number(replay.value.verdictRegressions),
        },
  }

  /** Null when any run has no known cost: a sum that leaves one out would read as the whole. */
  const micros = (list) => {
    const costs = list.map((r) => number(r.value.cost?.totalUsdMicros))
    return costs.includes(null) ? null : costs.reduce((sum, cost) => sum + cost, 0)
  }
  const perSuccess = (useCase, metric) => {
    const list = results.filter((r) => r.value.useCase === useCase)
    const successes = list.reduce((sum, r) => sum + (number(r.value.metrics?.[metric]?.k) ?? 0), 0)
    const cost = micros(list)
    return successes > 0 && cost !== null ? cost / 1e6 / successes : null
  }
  const total = micros(results)
  const aiSpend = {
    source: 'eval/results/*.json',
    liveUsd: total === null ? null : total / 1e6,
    ...(total === null ? { missing: 'a live run has no known cost' } : {}),
    liveCalls: results.reduce((sum, r) => sum + (r.value.items ?? []).reduce((turns, item) => turns + (number(item.turns) ?? 1), 0), 0),
    mockExcluded: true,
    costPerOnboardedLayoutUsd: perSuccess('template-draft', 'accepted'),
    costPerCorrectSuggestionUsd: perSuccess('match-suggest', 'precision'),
  }
  return { sections: { tourMatrix, benchmarks, rush, detectors, forecast, aiEvals, aiSpend }, problems }
}
