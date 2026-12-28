// Helpers of scripts/eval-replay.sh and scripts/eval-live.sh. Copies numbers from artifacts, never invents one.
//   node scripts/lib/eval-artifacts.mjs merge      backend/target/artifacts/eval-replay-<useCase>.json -> eval-replay.json
//   node scripts/lib/eval-artifacts.mjs table      eval/results/*.json -> the table in eval/README.md
//   node scripts/lib/eval-artifacts.mjs estimate <useCase> <split> <model>    worst-case cost of a live run
import { execFileSync } from 'node:child_process'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..')
const read = (file) => JSON.parse(fs.readFileSync(file, 'utf8'))
const [command, ...args] = process.argv.slice(2)

function commit() {
  try {
    return execFileSync('git', ['rev-parse', '--short', 'HEAD'], { cwd: root, stdio: ['ignore', 'pipe', 'ignore'] }).toString().trim()
  } catch {
    return null
  }
}

function merge() {
  const dir = path.join(root, 'backend', 'target', 'artifacts')
  const parts = ['template-draft', 'match-suggest'].map((useCase) => {
    const file = path.join(dir, `eval-replay-${useCase}.json`)
    if (!fs.existsSync(file)) throw new Error(`${file} is missing: the replay test of ${useCase} did not run`)
    return read(file)
  })
  const byProvenance = {}
  for (const part of parts) for (const [key, n] of Object.entries(part.byProvenance)) byProvenance[key] = (byProvenance[key] ?? 0) + n
  const sum = (key) => parts.reduce((total, part) => total + part[key], 0)
  const authoredOnly = Object.keys(byProvenance).every((key) => key === 'authored')
  const result = {
    stamp: { date: new Date().toISOString(), commit: commit(), os: `${os.type()} ${os.release()}`, cpus: os.cpus().length },
    label: authoredOnly ? 'replay of authored dev fixtures: tests the validators, not the model' : 'replay of stored answers',
    cases: sum('cases'),
    byProvenance,
    verdictRegressions: sum('verdictRegressions'),
    useCases: parts,
  }
  fs.writeFileSync(path.join(dir, 'eval-replay.json'), `${JSON.stringify(result, null, 2)}\n`)
  console.log(`eval-replay: ${result.cases} cases ${JSON.stringify(byProvenance)}, ${result.verdictRegressions} regressions (${result.label})`)
}

function table() {
  const dir = path.join(root, 'eval', 'results')
  const rate = (m) => {
    if (typeof m?.k !== 'number' || typeof m?.n !== 'number') return 'missing'
    return `${m.k}/${m.n}${Array.isArray(m.wilson95) ? ` [${m.wilson95.map((x) => `${(x * 100).toFixed(0)} %`).join(', ')}]` : ''}`
  }
  const rows = fs.readdirSync(dir).filter((name) => name.endsWith('.json')).sort().map((name) => {
    const r = read(path.join(dir, name))
    const [first, second] = r.useCase === 'template-draft' ? ['accepted', 'exact'] : ['coverage', 'precision']
    const cost = typeof r.cost?.totalUsdMicros === 'number' ? `$${(r.cost.totalUsdMicros / 1e6).toFixed(2)}` : 'missing'
    return `| [${r.date}](results/${name}) | ${r.useCase} | ${r.split} | ${r.model} | ${r.effort} | ${first} ${rate(r.metrics?.[first])}; ${second} ${rate(r.metrics?.[second])} | ${cost} | ${r.gate?.decision ?? 'n/a'} |`
  })
  const body = rows.length === 0
    ? 'No live run yet. No accuracy number is claimed for any model.'
    : ['| Run | Use case | Split | Model | Effort | Metrics (Wilson 95 %) | Cost (estimate) | Gate |', '|---|---|---|---|---|---|---|---|', ...rows].join('\n')
  const file = path.join(root, 'eval', 'README.md')
  const text = fs.readFileSync(file, 'utf8')
  const next = text.replace(/(<!-- eval-results:start -->\n)[\s\S]*(<!-- eval-results:end -->)/, (_, a, b) => `${a}${body}\n${b}`)
  fs.writeFileSync(file, next)
  console.log(`eval/README.md: ${rows.length} live runs`)
}

/** items x turns x (assumed input x input price + 16000 output tokens x output price), prices from application.yaml. */
function estimate(useCase, split, model) {
  const base = path.join(root, 'eval', useCase, 'items')
  const items = useCase === 'template-draft'
    ? fs.readdirSync(path.join(base, split)).filter((name) => name.endsWith('.json')).length
    : fs.readFileSync(path.join(base, `${split}.jsonl`), 'utf8').split('\n').filter((line) => line.trim()).length
  const yaml = fs.readFileSync(path.join(root, 'backend', 'src', 'main', 'resources', 'application.yaml'), 'utf8')
  const price = yaml.match(new RegExp(`^\\s+${model.replaceAll('.', '\\.')}:\\s*\\{ input: ([\\d.]+), output: ([\\d.]+)`, 'm'))
  if (!price) throw new Error(`no price for ${model} in application.yaml`)
  const turns = useCase === 'template-draft' ? 2 : 1
  const inputTokens = 12_000 // an assumption on the safe side, not a measurement
  const usd = (items * turns * (inputTokens * Number(price[1]) + 16_000 * Number(price[2]))) / 1e6
  console.log(`Worst case: ${items} items x ${turns} turn(s) x (${inputTokens} input + 16000 output tokens) = $${usd.toFixed(2)}`)
}

if (command === 'merge') merge()
else if (command === 'table') table()
else if (command === 'estimate' && args.length === 3) estimate(...args)
else {
  console.error('usage: eval-artifacts.mjs merge | table | estimate <useCase> <split> <model>')
  process.exit(2)
}
